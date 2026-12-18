package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;
import static org.jetlinks.pro.property.finance.service.InvoiceCompanyService.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.*;
import org.hswebframework.web.authorization.Authentication;
import org.jetlinks.pro.assets.*;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.payment.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import org.hswebframework.web.crud.query.QueryHelper;

/** 预览、申请和批准分别重读来源，按项目账期锁串行提交。 */
@Service
@RequiredArgsConstructor
public class CorrectionService {
    private static final ObjectMapper JSON = new ObjectMapper();

    static String snapshot(Object data) {
        try {
            return JSON.writeValueAsString(data);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize finance correction", e);
        }
    }

    private final FinanceScope scope;
    private final FinancialPeriodGate periods;
    private final BillingJobProperties properties;
    private final ReactiveRepository<CorrectionEntity, String> applications;
    private final WriteOffLedger writeOff;
    private final ReversalLedger reversal;

    public record Input(String sourceType, String sourceId, String reason, String token) {}
    public record Decision(Boolean approve, Long version, String reason) {}
    public record Page(int pageIndex, int pageSize, String status) {}
    public record Item(String number, String subject, String amount, String method, String date) {}
    public record Preview(String token, String sourceNo, String fullName, String customer,
                          String amount, List<Item> items, List<String> receipts) {}
    record Plan(String key, String space, Preview preview,
                java.util.function.BiFunction<CorrectionEntity, Authentication, Mono<Void>> execute) {}

    public Mono<PagerResult<CorrectionEntity>> query(String project, String kind, Page page) {
        var q = new QueryParamEntity();
        q.setPageIndex(Math.max(0, page.pageIndex()));
        q.setPageSize(Math.max(1, Math.min(100, page.pageSize())));
        q.toQuery().and("projectId", project).and("kind", kind).and("deleted", false).orderByDesc("createTime");
        if (page.status() != null && !page.status().isBlank()) q.toQuery().and("status", page.status());
        return scope.project(project, CrudAssetPermission.read)
                .then(FinanceSpaceQuery.inject(q, applications, CrudAssetPermission.read))
                .flatMap(secured -> QueryHelper.queryPager(secured, applications::createQuery));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of(properties.getZone())).withNano(0);
    }

    private Mono<Plan> prepare(String project, String kind, Input input, LocalDateTime time) {
        if (input.sourceId() == null || input.sourceId().isBlank() || input.sourceId().length() > 64
                || input.sourceType() == null) return Mono.error(error("correction_invalid", 400));
        return periods.assertOpen(project, time.toLocalDate())
                .then(Mono.defer(() -> "writeOff".equals(kind)
                        ? writeOff.prepare(project, input.sourceId())
                        : reversal.prepare(project, input, time)));
    }

    @Transactional
    public Mono<Preview> preview(String project, String kind, Input input) {
        return scope.project(project, CrudAssetPermission.save)
                .then(prepare(project, kind, input, now())).map(Plan::preview);
    }

    @Transactional
    public Mono<CorrectionEntity> apply(String project, String kind, Input input) {
        var time = now();
        return scope.project(project, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> prepare(project, kind, input, time).flatMap(plan -> {
                    var info = plan.preview();
                    if (!info.token().equals(input.token())) return Mono.error(error("correction_changed", 409));
                    var row = new CorrectionEntity();
                    row.setId(UUID.randomUUID().toString());
                    init(row, auth);
                    row.setKind(kind);
                    row.setProjectId(project);
                    row.setSpaceId(plan.space());
                    row.setSourceType(input.sourceType());
                    row.setSourceId(input.sourceId());
                    row.setSourceKey(plan.key());
                    row.setSourceNo(info.sourceNo());
                    row.setAmount(new BigDecimal(info.amount()));
                    row.setReason(reason(input.reason()));
                    row.setApplicantId(auth.getUser().getId());
                    row.setApplicant(FinanceScope.operatorName(auth));
                    row.setStatus("PENDING");
                    row.setSubmittedAt(time.toString());
                    row.setFingerprint(info.token());
                    row.setDetailJson(snapshot(info));
                    return applications.createQuery().where("projectId", project).and("kind", kind)
                            .and("sourceKey", plan.key()).and("status", "PENDING").and("deleted", false)
                            .count().flatMap(n -> n > 0 ? Mono.error(error("correction_pending", 409))
                                    : applications.insert(row).thenReturn(row));
                }));
    }

    private String reason(String value) {
        if (value == null || value.isBlank() || value.length() > 500) throw error("correction_invalid", 400);
        return value.strip();
    }

    @Transactional
    public Mono<Void> review(String project, String kind, String id, Decision request) {
        var time = now();
        var q = new QueryParamEntity();
        q.setForUpdate(true);
        return scope.project(project, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> applications.createQuery().setParam(q).where("projectId", project)
                        .and("id", id).and("kind", kind).and("deleted", false).fetchOne()
                        .switchIfEmpty(Mono.error(error("correction_changed", 409)))
                        .flatMap(row -> {
                            if (!"PENDING".equals(row.getStatus()) || request.approve() == null
                                    || !Objects.equals(row.getVersion(), request.version()))
                                return Mono.error(error("correction_changed", 409));
                            var note = request.approve() ? "通过" : reason(request.reason());
                            return permission(row.getSpaceId())
                                    .then(request.approve() ? execute(project, row, auth, time) : Mono.empty())
                                    .then(Mono.defer(() -> audit(applications.createUpdate(), auth, row.getVersion())
                                            .set("status", request.approve() ? "APPROVED" : "REJECTED")
                                            .set("reviewerId", auth.getUser().getId())
                                            .set("reviewer", FinanceScope.operatorName(auth))
                                            .set("reviewReason", note).set("reviewedAt", time.toString())
                                            .where("id", id).and("projectId", project).and("status", "PENDING")
                                            .and("version", row.getVersion()).execute().flatMap(SubjectService::changed)));
                        })).then();
    }

    private Mono<Void> execute(String project, CorrectionEntity row, Authentication auth, LocalDateTime time) {
        var input = new Input(row.getSourceType(), row.getSourceId(), row.getReason(), row.getFingerprint());
        return prepare(project, row.getKind(), input, time).flatMap(plan -> {
            if (!plan.key().equals(row.getSourceKey()) || !plan.space().equals(row.getSpaceId())
                    || !plan.preview().token().equals(input.token()))
                return Mono.error(error("correction_changed", 409));
            return plan.execute().apply(row, auth);
        });
    }

    static Mono<Void> permission(String space) {
        return AssetsHolder.assertPermission(AssetType.of("space"), space, CrudAssetPermission.save).then();
    }

    static QueryParamEntity locked() {
        var query = new QueryParamEntity();
        query.setForUpdate(true);
        return query;
    }
}
