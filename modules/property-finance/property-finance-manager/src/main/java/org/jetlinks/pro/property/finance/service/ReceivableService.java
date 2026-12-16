package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;
import static org.jetlinks.pro.property.finance.service.InvoiceCompanyService.audit;

import com.alibaba.fastjson.JSON;

import lombok.RequiredArgsConstructor;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.*;
import org.hswebframework.web.crud.query.QueryHelper;
import org.jetlinks.core.trace.MonoTracer;
import org.jetlinks.pro.assets.*;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.receivable.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import reactor.core.publisher.*;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDate;
import java.util.*;

/** 应收查询及状态维护，项目与空间双授权，历史客户和房屋以账单快照为准。 */
@Service
@RequiredArgsConstructor
public class ReceivableService {
    private static final AssetType SPACE = AssetType.of("space");
    public static final int EXPORT_LIMIT = 10000;
    private final FinanceScope scope;
    private final FinancialPeriodGate periodGate;
    private final ReactiveRepository<ReceivableEntity, String> bills;
    private final ReactiveRepository<ReceivableLogEntity, String> logs;
    private final ReceivablePresentationService presentation;

    public Mono<PagerResult<ReceivableView>> query(String project, QueryParamEntity input) {
        return scope.project(project, CrudAssetPermission.read)
                .flatMap(
                        info ->
                                secured(project, input)
                                        .flatMap(
                                                query ->
                                                        QueryHelper.transformPageResult(
                                                                QueryHelper.queryPager(
                                                                        query, bills::createQuery),
                                                                rows ->
                                                                        presentation.views(
                                                                                rows,
                                                                                info.name(),
                                                                                false))));
    }

    /** 先按账单快照核对全部收费对象及公司，再统计和分页，避免错选及空页。 */
    public Mono<PagerResult<ReceivableView>> offsetBills(
            String project, FundAccountEntity account, QueryParamEntity input) {
        input.toNestQuery(n -> n.and("spaceId", account.getSpaceId())
                .and("subjectId", account.getSubjectId()).gt("arrears", 0));
        return scope.project(project, CrudAssetPermission.read).flatMap(info ->
                secured(project, input).flatMap(query -> {
                    long start = (long) query.getPageIndex() * query.getPageSize();
                    var scan = query.clone();
                    scan.setPaging(false);
                    var selected = new ArrayList<ReceivableEntity>();
                    return bills.createQuery().setParam(scan).fetch()
                            .filter(row -> org.jetlinks.pro.property.finance.carry.CarryForwardRules.offsetMatches(row, account))
                            .index()
                            .doOnNext(entry -> {
                                if (entry.getT1() >= start && selected.size() < query.getPageSize())
                                    selected.add(entry.getT2());
                            })
                            .count()
                            .flatMap(count -> presentation.views(selected, info.name(), false)
                                    .map(rows -> PagerResult.of(Math.toIntExact(count), rows, query)));
                }));
    }

    private Mono<QueryParamEntity> secured(String project, QueryParamEntity input) {
        return Mono.defer(
                () -> {
                    var query = SubjectService.page(input);
                    query.setForUpdate(false);
                    // 强制约束在独立AND分组，调用方OR条件不能扩大项目或读取逻辑删除记录。
                    query.toNestQuery(
                            nested ->
                                    nested.and("projectId", project)
                                            .and("deleted", false)
                                            .nest()
                                            .isNull("split")
                                            .or()
                                            .is("split", false)
                                            .end());
                    if (query.getSorts().isEmpty())
                        query.toQuery().orderByDesc("createTime").orderByDesc("id");
                    return FinanceSpaceQuery.inject(query, bills, CrudAssetPermission.read);
                });
    }

    public Mono<ReceivableView> detail(String project, String id) {
        return scope.project(project, CrudAssetPermission.read)
                .flatMap(
                        info ->
                                row(project, id, false, false)
                                        .flatMap(
                                                row ->
                                                        AssetsHolder.assertPermission(
                                                                        SPACE,
                                                                        row.getSpaceId(),
                                                                        CrudAssetPermission.read)
                                                                .then(
                                                                        presentation.views(
                                                                                List.of(row),
                                                                                info.name(),
                                                                                true))
                                                                .map(views -> views.get(0))));
    }

    /** 删除后仍可按原账单身份查审计，先验证原账单空间授权，绝不单凭日志ID读取。 */
    public Mono<PagerResult<ReceivableLogView>> logs(
            String project, String id, QueryParamEntity input) {
        return scope.project(project, CrudAssetPermission.read)
                .then(row(project, id, false, true))
                .flatMap(
                        row ->
                                AssetsHolder.assertPermission(
                                        SPACE, row.getSpaceId(), CrudAssetPermission.read))
                .then(
                        Mono.defer(
                                () -> {
                                    var query = SubjectService.page(input);
                                    query.setForUpdate(false);
                                    query.toNestQuery(
                                            nested ->
                                                    nested.and("projectId", project)
                                                            .and("receivableId", id));
                                    if (query.getSorts().isEmpty())
                                        query.toQuery().orderByDesc("createTime").orderByDesc("id");
                                    return QueryHelper.transformPageResult(
                                            QueryHelper.queryPager(query, logs::createQuery),
                                            rows ->
                                                    Mono.just(
                                                            rows.stream()
                                                                    .map(ReceivableLogView::of)
                                                                    .toList()));
                                }));
    }

    @Transactional
    public Mono<Void> change(String project, String id, ChangeInput input, String operation) {
        return scope.project(
                        project,
                        "DELETE".equals(operation)
                                ? CrudAssetPermission.delete
                                : CrudAssetPermission.save)
                // 状态维护按本次操作日受期间保护，原账已结保护仍由 ReceivablePolicy 判断。
                .then(periodGate.assertOpen(project, LocalDate.now()))
                .then(scope.authenticated())
                .flatMap(
                        auth ->
                                Mono.defer(
                                        () -> {
                                            if (!Set.of("FREEZE", "UNFREEZE", "DELETE")
                                                            .contains(operation)
                                                    || input == null
                                                    || input.version() == null
                                                    || input.version() < 0
                                                    || input.reason() == null
                                                    || input.reason().isBlank()
                                                    || input.reason().trim().length() > 500)
                                                return Mono.error(
                                                        error("receivable_change_invalid", 400));
                                            return row(project, id, true, false)
                                                    .flatMap(
                                                            row ->
                                                                    AssetsHolder.assertPermission(
                                                                                    SPACE,
                                                                                    row
                                                                                            .getSpaceId(),
                                                                                    "DELETE"
                                                                                                    .equals(
                                                                                                            operation)
                                                                                            ? CrudAssetPermission
                                                                                                    .delete
                                                                                            : CrudAssetPermission
                                                                                                    .save)
                                                                            .then(
                                                                                    Mono.defer(
                                                                                            () -> {
                                                                                                if (!Objects
                                                                                                        .equals(
                                                                                                                input
                                                                                                                        .version(),
                                                                                                                row
                                                                                                                        .getVersion()))
                                                                                                    return Mono
                                                                                                            .error(
                                                                                                                    error(
                                                                                                                            "version_conflict",
                                                                                                                            409));
                                                                                                ReceivablePolicy
                                                                                                        .assertAllowed(
                                                                                                                row,
                                                                                                                operation);
                                                                                                var
                                                                                                        log =
                                                                                                                new ReceivableLogEntity();
                                                                                                log
                                                                                                        .setId(
                                                                                                                UUID.randomUUID()
                                                                                                                        .toString());
                                                                                                log
                                                                                                        .setProjectId(
                                                                                                                project);
                                                                                                log
                                                                                                        .setSpaceId(
                                                                                                                row
                                                                                                                        .getSpaceId());
                                                                                                log
                                                                                                        .setReceivableId(
                                                                                                                id);
                                                                                                log
                                                                                                        .setOperation(
                                                                                                                operation);
                                                                                                log
                                                                                                        .setReason(
                                                                                                                input.reason()
                                                                                                                        .trim());
                                                                                                log
                                                                                                        .setOperatorId(
                                                                                                                auth.getUser()
                                                                                                                        .getId());
                                                                                                log
                                                                                                        .setOperatorName(
                                                                                                                FinanceScope.operatorName(auth));
                                                                                                log
                                                                                                        .setCreateTime(
                                                                                                                System
                                                                                                                        .currentTimeMillis());
                                                                                                log
                                                                                                        .setBeforeVersion(
                                                                                                                row
                                                                                                                        .getVersion());
                                                                                                log
                                                                                                        .setBeforeJson(
                                                                                                                auditSnapshot(
                                                                                                                        row));
                                                                                                var
                                                                                                        update =
                                                                                                                audit(
                                                                                                                        bills
                                                                                                                                .createUpdate(),
                                                                                                                        auth,
                                                                                                                        row
                                                                                                                                .getVersion());
                                                                                                if ("DELETE"
                                                                                                        .equals(
                                                                                                                operation)) {
                                                                                                    row
                                                                                                            .setDeleted(
                                                                                                                    true);
                                                                                                    row
                                                                                                            .setDeletedTime(
                                                                                                                    log
                                                                                                                            .getCreateTime());
                                                                                                    update.set(
                                                                                                                    "deleted",
                                                                                                                    true)
                                                                                                            .set(
                                                                                                                    "deletedTime",
                                                                                                                    row
                                                                                                                            .getDeletedTime());
                                                                                                } else {
                                                                                                    row
                                                                                                            .setFrozen(
                                                                                                                    "FREEZE"
                                                                                                                            .equals(
                                                                                                                                    operation));
                                                                                                    update
                                                                                                            .set(
                                                                                                                    "frozen",
                                                                                                                    row
                                                                                                                            .getFrozen());
                                                                                                }
                                                                                                var
                                                                                                        beforeVersion =
                                                                                                                row
                                                                                                                        .getVersion();
                                                                                                row
                                                                                                        .setVersion(
                                                                                                                beforeVersion
                                                                                                                        + 1);
                                                                                                row
                                                                                                        .setModifyTime(
                                                                                                                log
                                                                                                                        .getCreateTime());
                                                                                                row
                                                                                                        .setModifierId(
                                                                                                                log
                                                                                                                        .getOperatorId());
                                                                                                row
                                                                                                        .setModifierName(
                                                                                                                log
                                                                                                                        .getOperatorName());
                                                                                                log
                                                                                                        .setAfterVersion(
                                                                                                                row
                                                                                                                        .getVersion());
                                                                                                log
                                                                                                        .setAfterJson(
                                                                                                                auditSnapshot(
                                                                                                                        row));
                                                                                                return update.where(
                                                                                                                "id",
                                                                                                                id)
                                                                                                        .and(
                                                                                                                "projectId",
                                                                                                                project)
                                                                                                        .and(
                                                                                                                "version",
                                                                                                                beforeVersion)
                                                                                                        .and(
                                                                                                                "deleted",
                                                                                                                false)
                                                                                                        .execute()
                                                                                                        .flatMap(
                                                                                                                SubjectService
                                                                                                                        ::changed)
                                                                                                        .then(
                                                                                                                logs
                                                                                                                        .insert(
                                                                                                                                log))
                                                                                                        .then();
                                                                                            })));
                                        }))
                .as(MonoTracer.create("/property/finance/receivable/change"));
    }

    static String auditSnapshot(ReceivableEntity row) {
        var snapshot = new LinkedHashMap<String, Object>();
        var wrapper = new org.springframework.beans.BeanWrapperImpl(row);
        for (var field : wrapper.getPropertyDescriptors()) {
            // Jackson注解不约束FastJSON；审计显式排除原始快照，并把金额转为精确文本。
            if (Set.of("class", "snapshotJson", "tenantId", "periodPrincipalAmount", "calculatedAsOfDate")
                    .contains(field.getName())) continue;
            var value = wrapper.getPropertyValue(field.getName());
            snapshot.put(
                    field.getName(),
                    value instanceof java.math.BigDecimal amount ? amount.toPlainString() : value);
        }
        return JSON.toJSONString(snapshot);
    }

    private Mono<ReceivableEntity> row(
            String project, String id, boolean lock, boolean includeDeleted) {
        var query = new QueryParamEntity();
        query.setForUpdate(lock);
        var builder = bills.createQuery().setParam(query).where("id", id).and("projectId", project);
        if (!includeDeleted) builder.and("deleted", false);
        return builder.fetchOne().switchIfEmpty(Mono.error(error("receivable_not_found", 404)));
    }

    /** 读取上限加一条以识别超限；不按分页截断后冒充完整导出。POI在有界弹性线程运行。 */
    public Mono<byte[]> export(String project, QueryParamEntity input) {
        return scope.project(project, CrudAssetPermission.read)
                .flatMap(
                        info ->
                                secured(project, input)
                                        .flatMapMany(
                                                query -> {
                                                    query.setPageIndex(0);
                                                    query.setPageSize(EXPORT_LIMIT + 1);
                                                    return bills.createQuery()
                                                            .setParam(query)
                                                            .fetch();
                                                })
                                        .collectList()
                                        .flatMap(
                                                rows ->
                                                        rows.size() > EXPORT_LIMIT
                                                                ? Mono.error(
                                                                        error(
                                                                                "receivable_export_limit",
                                                                                400))
                                                                : presentation
                                                                        .views(
                                                                                rows,
                                                                                info.name(),
                                                                                false)
                                                                        .flatMap(
                                                                                views ->
                                                                                        Mono
                                                                                                .fromCallable(
                                                                                                        () ->
                                                                                                                ReceivableWorkbook
                                                                                                                        .write(
                                                                                                                                views))
                                                                                                .subscribeOn(
                                                                                                        Schedulers
                                                                                                                .boundedElastic()))));
    }

    public record ChangeInput(Long version, String reason) {}
}
