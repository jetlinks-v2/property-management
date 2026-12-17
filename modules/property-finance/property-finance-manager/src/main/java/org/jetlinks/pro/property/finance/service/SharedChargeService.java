package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;
import static org.jetlinks.pro.property.finance.sharedcharge.SharedChargeMath.*;

import com.alibaba.fastjson.JSON;
import java.math.BigDecimal;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.apache.commons.codec.digest.DigestUtils;
import org.hswebframework.ezorm.core.param.SqlTerm;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.crud.query.QueryHelper;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.archive.PropertyHouseContext;
import org.jetlinks.pro.property.base.archive.PropertyHouseCustomer;
import org.jetlinks.pro.property.base.archive.PropertyHousePage;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.payment.FinanceDocumentNumbers;
import org.jetlinks.pro.property.finance.sharedcharge.*;
import org.jetlinks.pro.tenant.holder.TenantHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class SharedChargeService {
    private static final AssetType SPACE = AssetType.of("space");
    private final FinanceScope scope;
    private final FinancialPeriodGate periods;
    private final HouseArchiveSource houses;
    private final CollectionStandardSource standardSource;
    private final InvoiceCompanyService companies;
    private final ReactiveRepository<StandardEntity, String> standards;
    private final ReactiveRepository<SharedChargeEntity, String> batches;
    private final ReactiveRepository<SharedChargeLineEntity, String> lines;
    private final ReactiveRepository<ReceivableEntity, String> bills;
    private final ReactiveRepository<ReceivableLogEntity, String> logs;

    public record Detail(SharedChargeEntity batch, List<SharedChargeLineEntity> lines, String fingerprint) {}
    private record Selection(PropertyHouseContext context, PropertyHouseCustomer customer) {}
    private record Draft(Detail detail, StandardEntity standard, List<Selection> selections) {}

    public Mono<PagerResult<SharedChargeEntity>> query(String project, QueryParamEntity input, String spacePath) {
        var query = SubjectService.page(input);
        query.setForUpdate(false);
        query.toNestQuery(n -> n.and("projectId", project).and("deleted", false));
        if (query.getSorts().isEmpty()) query.toQuery().orderByDesc("createTime").orderByDesc("id");
        var memberQuery = new QueryParamEntity();
        memberQuery.setPaging(false);
        memberQuery.toNestQuery(n -> n.and("projectId", project));
        // A batch total is visible only when all its participating houses are visible.
        return scope.project(project, CrudAssetPermission.read)
                .then(Mono.defer(() -> FinanceSpaceQuery.inject(memberQuery, lines, CrudAssetPermission.read)))
                .flatMap(allowed -> {
                    var sql = lines.nativeQuery().select("spaceId").setParam(allowed).getSql();
                    var parameters = new ArrayList<>();
                    parameters.add(project);
                    parameters.addAll(Arrays.asList(sql.getParameters()));
                    String constraints = "id not in (select batch_id from pm_fin_shared_charge_line where project_id=? "
                            + "and space_id not in (" + sql.getSql() + "))";
                    if (spacePath != null && !spacePath.isBlank()) {
                        constraints += " and id in (select batch_id from pm_fin_shared_charge_line where project_id=? "
                                + "and (full_name=? or left(full_name,length(?))=?))";
                        parameters.addAll(List.of(project, spacePath, spacePath + "/", spacePath + "/"));
                    }
                    query.toQuery().accept(SqlTerm.of(constraints, parameters.toArray()));
                    return QueryHelper.queryPager(query, batches::createQuery);
                });
    }

    public Mono<Detail> detail(String project, String id) {
        return scope.project(project, CrudAssetPermission.read).then(find(project, id))
                .switchIfEmpty(Mono.error(error("shared_not_found", 404)))
                .flatMap(batch -> stored(batch, CrudAssetPermission.read));
    }

    public Flux<SubjectEntity> subjects(String project) {
        return scope.project(project, CrudAssetPermission.read).thenMany(standardSource.issuedSubjects(project));
    }

    public Flux<StandardEntity> options(String project, String subjectId) {
        return scope.project(project, CrudAssetPermission.read)
                .thenMany(standardSource.options(project, subjectId, SharedChargeMode.CODES));
    }

    public Mono<PropertyHouseContext> house(String project, String space) {
        return scope.project(project, CrudAssetPermission.read)
                .then(AssetsHolder.assertPermission(SPACE, space, CrudAssetPermission.read))
                .then(houses.context(project, space, false));
    }

    public Mono<PropertyHousePage> houses(String project, String space, String keyword, int page, int size) {
        return scope.project(project, CrudAssetPermission.read).then(houses.houses(project, space, keyword, page, size));
    }

    public Mono<Detail> preview(String project, SharedChargeInput input) {
        return scope.project(project, CrudAssetPermission.read)
                .then(Mono.defer(() -> draft(project, input, false)))
                .flatMap(draft -> rejectOverlap(draft.detail()).thenReturn(draft.detail()));
    }

    @Transactional
    public Mono<Detail> create(String project, SharedChargeInput input) {
        return scope.project(project, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> Mono.defer(() -> {
                    if (input == null || input.requestId() == null || !input.requestId().matches("[a-f0-9]{32}")
                            || input.fingerprint() == null)
                        throw error("shared_preview_changed", 409);
                    return TenantHolder.currentId().defaultIfEmpty("")
                            .flatMap(tenant -> periods.lock(project).flatMap(control ->
                                    replay(project, input).switchIfEmpty(Mono.defer(() ->
                                            draft(project, input, true).flatMap(draft ->
                                                    commit(input, auth, tenant, control, draft))))));
                }));
    }

    private Mono<Detail> replay(String project, SharedChargeInput input) {
        return find(project, input.requestId()).flatMap(batch -> {
            if (!batch.getFingerprint().equals(input.fingerprint())) throw error("shared_preview_changed", 409);
            return stored(batch, CrudAssetPermission.save);
        });
    }

    private Mono<SharedChargeEntity> find(String project, String id) {
        return batches.createQuery().where("id", id).and("projectId", project).and("deleted", false).fetchOne();
    }

    private Mono<Detail> stored(SharedChargeEntity batch, CrudAssetPermission permission) {
        return lines.createQuery().where("batchId", batch.getId()).and("projectId", batch.getProjectId())
                .fetch()
                .concatMap(line -> AssetsHolder.assertPermission(SPACE, line.getSpaceId(), permission).thenReturn(line))
                .sort(Comparator.comparing(SharedChargeLineEntity::getFullName).thenComparing(SharedChargeLineEntity::getSpaceId))
                .collectList().map(rows -> new Detail(batch, rows, batch.getFingerprint()));
    }

    private Mono<Draft> draft(String project, SharedChargeInput input, boolean lock) {
        var targets = validate(input);
        var permission = lock ? CrudAssetPermission.save : CrudAssetPermission.read;
        return standards.createQuery().where("id", input.standardId()).and("projectId", project)
                .and("deleted", false).in("billingMethod", SharedChargeMode.CODES).fetchOne()
                .switchIfEmpty(Mono.error(error("shared_standard", 409)))
                .flatMap(initial -> {
                    var company = initial.getCompanyId();
                    // Company, subject and standard locks serialize overlapping writes even across different standards.
                    Mono<Void> guard = lock ? (company == null ? Mono.empty() : companies.company(company, true))
                            .then(standardSource.lock(project, company, Set.of(initial.getId()))) : Mono.empty();
                    return guard.then(standardSource.current(project, initial.getId(), company));
                })
                .flatMap(standard -> {
                    if (!SharedChargeMode.CODES.contains(standard.getBillingMethod())
                            || (standard.getExecuteDate() != null && standard.getExecuteDate().compareTo(input.periodStart().toString()) > 0)
                            || (standard.getCancelDate() != null && standard.getCancelDate().compareTo(input.periodEnd().toString()) < 0))
                        return Mono.error(error("shared_standard", 409));
                    return Flux.fromIterable(targets)
                            .concatMap(target -> AssetsHolder.assertPermission(SPACE, target.spaceId(), permission)
                                    .then(houses.context(project, target.spaceId(), lock))
                                    .switchIfEmpty(Mono.error(error("shared_house", 409)))
                                    .map(context -> select(project, target, context)))
                            .collectList().map(selected -> calculate(project, input, standard, selected));
                });
    }

    private static List<SharedChargeInput.House> validate(SharedChargeInput input) {
        if (input == null || input.standardId() == null || input.standardId().isBlank() || input.standardId().length() > 64
                || input.periodStart() == null || input.periodEnd() == null || input.receivableDate() == null
                || input.dueDate() == null || input.periodEnd().isBefore(input.periodStart()) || input.dueDate().isBefore(input.receivableDate())
                || input.houses() == null || input.houses().isEmpty() || input.houses().size() > 200)
            throw error("shared_input", 400);
        var visited = new HashSet<String>();
        for (var target : input.houses()) {
            if (target == null || target.spaceId() == null || target.spaceId().isBlank() || target.spaceId().length() > 64
                    || !visited.add(target.spaceId())) throw error("shared_input", 400);
        }
        return input.houses().stream().sorted(Comparator.comparing(SharedChargeInput.House::spaceId)).toList();
    }

    private static Selection select(String project, SharedChargeInput.House target, PropertyHouseContext context) {
        if (!project.equals(context.house().projectId()) || !target.spaceId().equals(context.house().spaceId()))
            throw error("shared_house", 409);
        var customers = context.customers();
        var customer = customers.size() == 1 && (target.relationshipId() == null || target.relationshipId().isBlank())
                ? customers.get(0) : customers.stream()
                        .filter(row -> Objects.equals(target.relationshipId(), row.relationshipId())).findFirst()
                        .orElseThrow(() -> error("shared_customer", 409));
        return new Selection(context, customer);
    }

    private static Draft calculate(String project, SharedChargeInput input, StandardEntity standard,
            List<Selection> selected) {
        var mode = SharedChargeMode.valueOf(standard.getBillingMethod());
        var batch = new SharedChargeEntity();
        batch.setProjectId(project);
        batch.setSubjectId(standard.getSubjectId());
        batch.setSubjectName(standard.getSubjectName());
        batch.setStandardId(standard.getId());
        batch.setStandardName(standard.getStandardName());
        batch.setMode(mode.name());
        batch.setFormula(mode.formula().formulaDisplay());
        batch.setPeriodStart(input.periodStart().toString());
        batch.setPeriodEnd(input.periodEnd().toString());
        batch.setReceivableDate(input.receivableDate().toString());
        batch.setDueDate(input.dueDate().toString());
        batch.setHouseCount(selected.size());

        BigDecimal base = switch (mode) {
            case SHARED_TOTAL -> positive(input.totalAmount(), 2);
            case SHARED_USAGE -> {
                batch.setUsage(positive(input.usage(), 3));
                batch.setPrice(positive(standard.getPrice()));
                yield batch.getUsage().multiply(batch.getPrice());
            }
            case SHARED_FIXED -> {
                batch.setPrice(positive(standard.getPrice()));
                yield batch.getPrice();
            }
        };
        batch.setAmount(money(mode == SharedChargeMode.SHARED_FIXED ? base.multiply(BigDecimal.valueOf(selected.size())) : base));
        var amounts = mode == SharedChargeMode.SHARED_FIXED
                ? Collections.nCopies(selected.size(), money(base))
                : divide(batch.getAmount(), selected.stream().map(s -> new Weight(s.context().house().spaceId(),
                        s.context().house().buildingArea())).toList());
        var rows = new ArrayList<SharedChargeLineEntity>(selected.size());
        for (int i = 0; i < selected.size(); i++) {
            var item = selected.get(i);
            var house = item.context().house();
            var line = new SharedChargeLineEntity();
            line.setProjectId(project);
            line.setSubjectId(batch.getSubjectId());
            line.setSpaceId(house.spaceId());
            line.setFullName(house.fullName());
            line.setBuildingArea(house.buildingArea());
            line.setRelationshipId(item.customer().relationshipId());
            line.setCustomerName(item.customer().name());
            line.setPeriodStart(batch.getPeriodStart());
            line.setPeriodEnd(batch.getPeriodEnd());
            line.setAmount(amounts.get(i));
            rows.add(line);
        }
        batch.setReceivableCount((int) amounts.stream().filter(a -> a.signum() > 0).count());
        var identity = selected.stream().map(item -> Arrays.asList(item.context().house().spaceId(),
                item.context().house().version(), item.customer().relationshipId(), item.customer().relationshipVersion(),
                item.customer().customerId(), item.customer().customerVersion())).toList();
        var fingerprint = DigestUtils.sha256Hex(JSON.toJSONString(Arrays.asList(batch, rows, standard.getVersion(), identity)));
        batch.setFingerprint(fingerprint);
        return new Draft(new Detail(batch, rows, fingerprint), standard, selected);
    }

    private Mono<Void> rejectOverlap(Detail detail) {
        var batch = detail.batch();
        var spaceIds = detail.lines().stream().filter(row -> row.getAmount().signum() > 0)
                .map(SharedChargeLineEntity::getSpaceId).toList();
        return lines.createQuery().where("projectId", batch.getProjectId()).and("subjectId", batch.getSubjectId())
                .in("spaceId", spaceIds).and("periodStart", "lte", batch.getPeriodEnd())
                .and("periodEnd", "gte", batch.getPeriodStart()).and("amount", "gt", BigDecimal.ZERO)
                .fetchOne().flatMap(row -> Mono.error(error("shared_overlap", 409))).then();
    }

    private Mono<Detail> commit(SharedChargeInput input, Authentication auth, String tenant,
            FinancialPeriodControlEntity control, Draft draft) {
        var detail = draft.detail();
        if (!detail.fingerprint().equals(input.fingerprint())) throw error("shared_preview_changed", 409);
        return periods.assertOpen(control, input.periodStart())
                .then(periods.assertOpen(control, input.receivableDate()))
                .then(rejectOverlap(detail))
                .then(Mono.defer(() -> persist(input, auth, tenant, control, draft)));
    }

    private Mono<Detail> persist(SharedChargeInput input, Authentication auth, String tenant,
            FinancialPeriodControlEntity control, Draft draft) {
        var batch = draft.detail().batch();
        batch.setId(input.requestId());
        batch.setBillNo(FinanceDocumentNumbers.next("GT"));
        InvoiceCompanyService.init(batch, auth);
        var receipts = new ArrayList<ReceivableEntity>();
        var events = new ArrayList<ReceivableLogEntity>();
        var rows = draft.detail().lines();
        var totalArea = SharedChargeMode.SHARED_FIXED.name().equals(batch.getMode()) ? null
                : rows.stream().map(SharedChargeLineEntity::getBuildingArea).reduce(BigDecimal.ZERO, BigDecimal::add);
        for (int i = 0; i < rows.size(); i++) {
            var line = rows.get(i);
            line.setId(UUID.randomUUID().toString());
            line.setBatchId(batch.getId());
            if (line.getAmount().signum() <= 0) continue;
            var selected = draft.selections().get(i);
            var bill = SharedChargeBills.create(batch, line, totalArea, tenant, draft.standard(),
                    selected.context(), selected.customer(), control, auth);
            line.setReceivableId(bill.getId());
            line.setReceivableNo(bill.getBillNo());
            receipts.add(bill);
            events.add(SharedChargeBills.log(bill, auth));
        }
        return batches.insert(batch).then(lines.insertBatch(Flux.just(rows)))
                .then(bills.insertBatch(Flux.just(receipts))).then(logs.insertBatch(Flux.just(events)))
                .thenReturn(draft.detail());
    }
}
