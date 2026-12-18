package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;
import static org.jetlinks.pro.property.finance.service.InvoiceCompanyService.*;

import com.alibaba.fastjson.JSON;

import lombok.RequiredArgsConstructor;

import org.hswebframework.ezorm.core.param.Term;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.crud.query.QueryHelper;
import org.hswebframework.web.i18n.LocaleUtils;
import org.jetlinks.core.trace.MonoTracer;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.calculation.ChargeFormulaParser;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.standard.*;
import org.jetlinks.pro.property.finance.tax.TaxItemRules;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.util.*;

/** 项目收费标准使用授权项目边界、统一安全公式和可冻结的完整税务规则。 */
@Service
@RequiredArgsConstructor
public class StandardService {
    private final FinanceScope scope;
    private final ReactiveRepository<
                    org.jetlinks.pro.property.finance.entity.FundAccountEntity, String>
            fundAccounts;
    private final TaxItemService taxes;
    private final SubjectService subjects;
    private final SubjectCategoryService categories;
    private final FormulaVariableService variables;
    private final ChargeFormulaParser parser;
    private final ReactiveRepository<StandardEntity, String> standards;
    private final ReactiveRepository<ProjectSubjectEntity, String> projectSubjects;
    private final ReactiveRepository<SubjectEntity, String> subjectRepository;
    private final ReactiveRepository<StandardVariableReferenceEntity, String> references;
    private final ReactiveRepository<HouseSettingEntity, String> houseSettings;
    private final ReactiveRepository<PaymentAllocationEntity, String> paymentLines;
    private final ReactiveRepository<ActivityEntity, String> activities;

    public Mono<PagerResult<StandardView>> repairStandards(
            String project, QueryParamEntity input, String category, String subjectId) {
        if (subjectId == null || subjectId.isBlank()) return Mono.error(error("standard_invalid", 400));
        var today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        return scope.project(project, CrudAssetPermission.read)
                .then(projectSubjects.createQuery().where("projectId", project).and("subjectId", subjectId)
                        .and("deleted", false).fetchOne())
                .flatMap(link -> subjectRepository.createQuery().where("id", link.getSubjectId())
                        .and("enabled", true).and("deleted", false).fetchOne())
                .flatMap(subject -> {
                    input.toNestQuery(q -> q.in("billingMethod", RepairBillingMode.CODES));
                    return list(project, input, category, subjectId, "EFFECTIVE", today);
                })
                .switchIfEmpty(Mono.fromSupplier(() -> PagerResult.of(0, List.of(), SubjectService.page(input))));
    }

    public Mono<PagerResult<StandardView>> query(
            String projectId,
            QueryParamEntity input,
            String categoryId,
            String subjectId,
            String effectiveStatus,
            LocalDate businessDate) {
        LocalDate date = businessDate == null ? LocalDate.now() : businessDate;
        return scope.project(projectId, CrudAssetPermission.read)
                .then(list(projectId, input, categoryId, subjectId, effectiveStatus, date));
    }

    private Mono<PagerResult<StandardView>> list(String projectId, QueryParamEntity input, String categoryId,
                                                String subjectId, String effectiveStatus, LocalDate date) {
        return buildQuery(projectId, input, categoryId, subjectId, effectiveStatus, date, false)
                .flatMap(
                        query ->
                                QueryHelper.transformPageResult(
                                        QueryHelper.queryPager(query, standards::createQuery),
                                        rows ->
                                                Flux.fromIterable(rows)
                                                        .map(row -> StandardView.forDisplay(row, date, false))
                                                        .collectList()));
    }

    public Mono<byte[]> export(
            String projectId,
            QueryParamEntity input,
            String categoryId,
            String subjectId,
            String effectiveStatus,
            LocalDate businessDate) {
        LocalDate date = businessDate == null ? LocalDate.now() : businessDate;
        return scope.project(projectId, CrudAssetPermission.read)
                .then(
                        buildQuery(
                                projectId,
                                input,
                                categoryId,
                                subjectId,
                                effectiveStatus,
                                date,
                                true))
                .flatMapMany(query -> standards.createQuery().setParam(query).fetch())
                .map(row -> StandardView.of(row, date))
                .collectList()
                .flatMap(
                        rows ->
                                Mono.fromCallable(() -> StandardWorkbook.write(rows))
                                        .subscribeOn(
                                                reactor.core.scheduler.Schedulers
                                                        .boundedElastic()));
    }

    private Mono<QueryParamEntity> buildQuery(
            String projectId,
            QueryParamEntity input,
            String categoryId,
            String subjectId,
            String status,
            LocalDate date,
            boolean export) {
        return categories
                .descendants(projectId, categoryId)
                .flatMap(
                        ids -> {
                            Mono<List<String>> matching =
                                    ids.isEmpty()
                                            ? Mono.just(List.of())
                                            : projectSubjects.createQuery().where("projectId", projectId)
                                                    .in("categoryId", ids)
                                                    .and("deleted", false)
                                                    .fetch()
                                                    .map(ProjectSubjectEntity::getSubjectId)
                                                    .collectList();
                            return matching.map(
                                    subjectIds -> {
                                        var query = TaxItemService.bounded(input);
                                        query.setTerms(effectiveStatusTerms(query.getTerms(), date));
                                        if (export) query.noPaging();
                                        if (query.getSorts().isEmpty())
                                            query.toQuery()
                                                    .orderByDesc("createTime")
                                                    .orderByDesc("id");
                                        query.toNestQuery(
                                                nested -> {
                                                    nested.and("projectId", projectId)
                                                            .and("deleted", false);
                                                    if (subjectId != null && !subjectId.isBlank())
                                                        nested.and("subjectId", subjectId);
                                                    if (!ids.isEmpty())
                                                        nested.in(
                                                                "subjectId",
                                                                subjectIds.isEmpty()
                                                                        ? List.of("")
                                                                        : subjectIds);
                                                    if (status != null && !status.isBlank()) {
                                                        nested.accept(effectiveDateTerm(status, date));
                                                    }
                                                });
                                        return query;
                                    });
                        });
    }

    private static List<Term> effectiveStatusTerms(List<Term> terms, LocalDate date) {
        var rewritten = new ArrayList<Term>(terms.size());
        for (var term : terms) {
            if ("effectiveStatus".equals(term.getColumn())) {
                if (!"eq".equals(term.getTermType()) || !term.getTerms().isEmpty())
                    throw error("standard_invalid", 400);
                var status = effectiveDateTerm(Objects.toString(term.getValue(), ""), date);
                status.setType(term.getType());
                rewritten.add(status);
            } else {
                term.setTerms(effectiveStatusTerms(term.getTerms(), date));
                rewritten.add(term);
            }
        }
        return rewritten;
    }

    private static Term effectiveDateTerm(String status, LocalDate date) {
        var filter = new QueryParamEntity();
        var query = filter.toQuery();
        var day = date.toString();
        if (!"PENDING_CONFIRMATION".equals(status))
            query.nest().isNull("pendingConfirmation").or().is("pendingConfirmation", false).end();
        switch (status) {
            case "PENDING_CONFIRMATION" -> query.and("pendingConfirmation", true);
            case "NOT_STARTED" -> query.gt("executeDate", day);
            case "EXPIRED" -> query.lt("cancelDate", day);
            case "EFFECTIVE" -> {
                query.nest().isNull("executeDate").or().lte("executeDate", day).end();
                query.nest().isNull("cancelDate").or().gte("cancelDate", day).end();
            }
            default -> throw error("standard_invalid", 400);
        }
        var group = new Term();
        group.setTerms(filter.getTerms());
        return group;
    }

    public Mono<StandardView> detail(String projectId, String id) {
        return scope.project(projectId, CrudAssetPermission.read)
                .then(standard(projectId, id, false))
                .map(row -> StandardView.forDisplay(row, LocalDate.now(), true));
    }

    public Mono<StandardView> editDetail(String projectId, String id) {
        return scope.project(projectId, CrudAssetPermission.save)
                .then(standard(projectId, id, false))
                .map(row -> StandardView.of(row, LocalDate.now()));
    }

    public Mono<StandardRules.FormulaResult> validateFormula(
            String projectId, String expression, String display) {
        return scope.project(projectId, CrudAssetPermission.read)
                .thenMany(variables.definitions(projectId, false))
                .collectList()
                .map(
                        definitions ->
                                StandardRules.formula(parser, expression, display, definitions));
    }

    @Transactional
    public Mono<StandardView> create(String projectId, StandardInput input) {
        return scope.project(projectId, CrudAssetPermission.save)
                .then(scope.authenticated())
                .flatMap(auth -> Mono.defer(() -> save(projectId, null, input, auth)))
                .onErrorMap(StandardService::duplicate)
                .as(MonoTracer.create("/property/finance/standard/create"));
    }

    @Transactional
    public Mono<StandardView> update(String projectId, String id, StandardInput input) {
        return scope.project(projectId, CrudAssetPermission.save)
                .then(scope.authenticated())
                .flatMap(auth -> Mono.defer(() -> save(projectId, id, input, auth)))
                .onErrorMap(StandardService::duplicate)
                .as(MonoTracer.create("/property/finance/standard/update"));
    }

    private Mono<StandardView> save(
            String projectId, String id, StandardInput input, Authentication auth) {
        var next = StandardRules.validate(input);
        next.setProjectId(projectId);
        // 上游对象锁在标准之前；更换关联不需要锁旧上游对象，旧引用在CAS成功前仍可阻止删除。
        return requireSubject(projectId, next.getSubjectId(), next)
                .doOnNext(
                        subject -> {
                            next.setSubjectName(subject.getName());
                        })
                .thenMany(variables.definitions(projectId, true))
                .collectList()
                .flatMap(
                        definitions -> {
                            var used = StandardRules.applyFormula(parser, next, input, definitions);
                                    return id == null
                                    ? insert(next, auth, used)
                                    : standard(projectId, id, true)
                                            .flatMap(
                                                    old ->
                                                            replace(
                                                                    old,
                                                                    next,
                                                                    input,
                                                                    auth,
                                                                    used));
                        })
                .map(saved -> StandardView.of(saved, LocalDate.now()));
    }

    private Mono<SubjectEntity> requireSubject(String projectId, String subjectId, StandardEntity next) {
        return subjects.subject(subjectId, true)
                .flatMap(
                        subject -> {
                            if (!Boolean.TRUE.equals(subject.getEnabled()))
                                return Mono.error(error("standard_subject_unavailable", 409));
                            var query = new QueryParamEntity();
                            query.setForUpdate(true);
                            return projectSubjects
                                    .createQuery()
                                    .setParam(query)
                                    .where("projectId", projectId)
                                    .and("subjectId", subjectId)
                                    .and("deleted", false)
                                    .fetchOne()
                                    .switchIfEmpty(
                                            Mono.error(error("standard_subject_unavailable", 409)))
                                    .flatMap(relation -> {
                                        next.setCategoryId(relation.getCategoryId());
                                        if (!Boolean.TRUE.equals(relation.getInvoiceEnabled())) return Mono.just(subject);
                                        return taxes.related(projectId, relation.getCompanyId(), false)
                                                .flatMap(company -> taxes.item(relation.getTaxItemId(), false)
                                                        .filter(item -> item.getCompanyId().equals(company.getId()) && Boolean.TRUE.equals(item.getEnabled()))
                                                        .switchIfEmpty(Mono.error(error("tax_unavailable", 409)))
                                                        .map(item -> ProjectSubjectService.snapshot(company, item)))
                                                .map(snapshot -> {
                                        next.setCompanyId(relation.getCompanyId());
                                        next.setTaxItemId(relation.getTaxItemId());
                                        next.setTaxSnapshotJson(snapshot);
                                                    return subject;
                                                });
                                    });
                        });
    }

    private Mono<StandardEntity> insert(
            StandardEntity next, Authentication auth, List<VariableDefinition> used) {
        next.setId(UUID.randomUUID().toString());
        init(next, auth);
        // 沿用科目编码规则，编码只在创建时生成，由项目内唯一约束兜底。
        next.setStandardCode(
                "BZ"
                        + UUID.randomUUID()
                                .toString()
                                .replace("-", "")
                                .substring(0, 16)
                                .toUpperCase(Locale.ROOT));
        next.setCodeKey(next.getStandardCode().toLowerCase(Locale.ROOT));
        next.setFormulaVersion(0L);
        return standards.insert(next).then(replaceReferences(next.getId(), used)).thenReturn(next);
    }

    private Mono<StandardEntity> replace(
            StandardEntity old,
            StandardEntity next,
            StandardInput input,
            Authentication auth,
            List<VariableDefinition> used) {
        Long version = input.getVersion();
        if (!Objects.equals(old.getVersion(), version))
            return Mono.error(error("version_conflict", 409));
        // 编码为稳定身份，旧客户端传入的编码及人工历史编码都不参与普通编辑。
        if (Boolean.TRUE.equals(old.getPendingConfirmation()) && !Boolean.TRUE.equals(input.getConfirmPrice()))
            throw error("standard_confirm_price", 400);
        if (ProjectFeeDefaults.builtinRepair(old) && RepairBillingMode.CODES.contains(next.getBillingMethod())
                && next.getMaterialPrice() == null) throw error("standard_invalid_amount", 400);
        next.setPendingConfirmation(false);
        next.setFormulaVersion(old.getFormulaVersion() + 1);
        var update = audit(standards.createUpdate(), auth, version);
        var wrapper = new BeanWrapperImpl(next);
        for (var property : wrapper.getPropertyDescriptors()) {
            String field = property.getName();
            if (property.getWriteMethod() == null
                    || List.of(
                                    "id",
                                    "standardCode",
                                    "builtinTemplateId",
                                    "codeKey",
                                    "version",
                                    "deleted",
                                    "deletedTime",
                                    "createTime",
                                    "modifyTime",
                                    "modifierId",
                                    "modifierName")
                            .contains(field)) continue;
            Object value = wrapper.getPropertyValue(field);
            if (value == null) update.setNull(field);
            else update.set(field, value);
        }
        return update.where("id", old.getId())
                .and("projectId", old.getProjectId())
                .and("version", version)
                .and("deleted", false)
                .execute()
                .flatMap(SubjectService::changed)
                .then(replaceReferences(old.getId(), used))
                .then(standard(old.getProjectId(), old.getId(), false));
    }

    private Mono<Void> replaceReferences(String standardId, List<VariableDefinition> used) {
        var rows =
                used.stream()
                        .filter(variable -> variable.scopeType().equals("PROJECT"))
                        .map(
                                variable -> {
                                    var reference = new StandardVariableReferenceEntity();
                                    reference.setId(UUID.randomUUID().toString());
                                    reference.setStandardId(standardId);
                                    reference.setVariableId(variable.id());
                                    return reference;
                                })
                        .toList();
        return references
                .createDelete()
                .where("standardId", standardId)
                .execute()
                .then(
                        rows.isEmpty()
                                ? Mono.empty()
                                : references.insertBatch(Flux.just(rows)).then());
    }

    @Transactional
    public Mono<Void> delete(String projectId, String id, Long version) {
        return scope.project(projectId, CrudAssetPermission.save)
                .then(scope.authenticated())
                .flatMap(
                        auth ->
                                standard(projectId, id, true)
                                        .flatMap(
                                                old -> {
                                                    if (!Objects.equals(old.getVersion(), version))
                                                        return Mono.error(
                                                                error("version_conflict", 409));
                                                    if (ProjectFeeDefaults.isBuiltinStandard(old))
                                                        return Mono.error(error("builtin_delete", 409));
                                                    return activities
                                                            .createQuery()
                                                            .where("standardId", id)
                                                            .and("deleted", false)
                                                            .fetchOne()
                                                            .hasElement()
                                                            .flatMap(
                                                                    used ->
                                                                            used
                                                                                    ? Mono.error(
                                                                                            error(
                                                                                                    "standard_referenced",
                                                                                                    409))
                                                                                    : Mono.empty())
                                                            .then(
                                                                    paymentLines
                                                                            .createQuery()
                                                                            .where("standardId", id)
                                                                            .and(
                                                                                    "projectId",
                                                                                    projectId)
                                                                            .fetchOne()
                                                                            .hasElement()
                                                                            .flatMap(
                                                                                    used ->
                                                                                            used
                                                                                                    ? Mono
                                                                                                            .error(
                                                                                                                    error(
                                                                                                                            "standard_referenced",
                                                                                                                            409))
                                                                                                    : Mono
                                                                                                            .empty()))
                                                            .then(
                                                                    fundAccounts
                                                                            .createQuery()
                                                                            .where("standardId", id)
                                                                            .and("deleted", false)
                                                                            .fetchOne()
                                                                            .hasElement())
                                                            .flatMap(
                                                                    used ->
                                                                            used
                                                                                    ? Mono.error(
                                                                                            error(
                                                                                                    "standard_referenced",
                                                                                                    409))
                                                                                    : Mono.empty())
                                                            .then(
                                                                    houseSettings
                                                                            .createQuery()
                                                                            .where("standardId", id)
                                                                            .and("deleted", false)
                                                                            .fetchOne()
                                                                            .hasElement()
                                                                            .flatMap(
                                                                                    used ->
                                                                                            used
                                                                                                    ? Mono
                                                                                                            .error(
                                                                                                                    error(
                                                                                                                            "standard_referenced",
                                                                                                                            409))
                                                                                                    : Mono
                                                                                                            .empty()))
                                                            .then(
                                                                    audit(
                                                                                    standards
                                                                                            .createUpdate(),
                                                                                    auth,
                                                                                    version)
                                                                            .set("deleted", true)
                                                                            .set(
                                                                                    "deletedTime",
                                                                                    System
                                                                                            .currentTimeMillis())
                                                                            .where("id", id)
                                                                            .and(
                                                                                    "projectId",
                                                                                    projectId)
                                                                            .and("version", version)
                                                                            .and("deleted", false)
                                                                            .execute()
                                                                            .flatMap(
                                                                                    SubjectService
                                                                                            ::changed)
                                                                            .then(
                                                                                    references
                                                                                            .createDelete()
                                                                                            .where(
                                                                                                    "standardId",
                                                                                                    id)
                                                                                            .execute())
                                                                            .then());
                                                }))
                .as(MonoTracer.create("/property/finance/standard/delete"));
    }

    private Mono<StandardEntity> standard(String projectId, String id, boolean lock) {
        var query = new QueryParamEntity();
        query.setForUpdate(lock);
        return standards
                .createQuery()
                .setParam(query)
                .where("id", id)
                .and("projectId", projectId)
                .and("deleted", false)
                .fetchOne()
                .switchIfEmpty(Mono.error(error("standard_not_found", 404)));
    }

    public Mono<PagerResult<TaxItemEntity>> taxOptions(String projectId, QueryParamEntity input) {
        var query = TaxItemService.bounded(input);
        query.toNestQuery(nested -> nested.and("enabled", true));
        if (query.getSorts().isEmpty()) query.toQuery().orderByAsc("goodsName").orderByAsc("id");
        return taxes.query(projectId, query);
    }

    public Mono<Map<String, Object>> options(String projectId) {
        return scope.project(projectId, CrudAssetPermission.read)
                .thenMany(
                        projectSubjects
                                .createQuery()
                                .where("projectId", projectId)
                                .and("deleted", false)
                                .fetch())
                .collectMap(ProjectSubjectEntity::getSubjectId)
                .flatMap(bySubject -> {
                            var ids = bySubject.keySet();
                            var subjectQuery = new QueryParamEntity();
                            subjectQuery.noPaging();
                            subjectQuery.orderBy("name");
                            subjectQuery.orderBy("id");
                            Mono<List<SubjectEntity>> issued =
                                    ids.isEmpty()
                                            ? Mono.just(List.of())
                                            : subjectRepository
                                                    .createQuery()
                                                    .setParam(subjectQuery)
                                                    .in("id", ids)
                                                    .and("deleted", false)
                                                    .and("enabled", true)
                                                    .fetch()
                                                    .collectList();
                            return categories.list(projectId)
                                    .collectList()
                                    .flatMap(
                                            categoryRows ->
                                                    issued.flatMap(
                                                            subjectRows ->
                                                                    variables
                                                                            .definitions(
                                                                                    projectId,
                                                                                    false)
                                                                            .filter(
                                                                                    VariableDefinition
                                                                                            ::enabled)
                                                                            .collectList()
                                                                            // 数据库回调可能切换线程，选项翻译必须使用订阅者的请求语言。
                                                                            .flatMap(
                                                                                    definitions -> LocaleUtils.doInReactive(() -> {
                                                                                        var result =
                                                                                                StandardOptions
                                                                                                        .enums();
                                                                                        result.put(
                                                                                                "categories",
                                                                                                categoryRows);
                                                                                        result.put(
                                                                                                "subjects",
                                                                                                subjectRows.stream().map(row -> {
                                                                                                    var option = (com.alibaba.fastjson.JSONObject) com.alibaba.fastjson.JSON.toJSON(row);
                                                                                                    option.put("categoryId", bySubject.get(row.getId()).getCategoryId());
                                                                                                    return option;
                                                                                                }).toList());
                                                                                        result.put(
                                                                                                "variables",
                                                                                                definitions);
                                                                                        return result;
                                                                                    }))));
                        });
    }


    static Throwable duplicate(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause())
            if (cause instanceof org.springframework.dao.DuplicateKeyException
                    || cause
                            instanceof org.hswebframework.ezorm.rdb.exception.DuplicateKeyException)
                return error("standard_duplicate", 409);
        return failure;
    }

}
