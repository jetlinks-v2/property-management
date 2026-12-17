package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;
import static org.jetlinks.pro.property.finance.service.InvoiceCompanyService.*;

import lombok.RequiredArgsConstructor;
import com.alibaba.fastjson.JSON;
import org.springframework.beans.BeanWrapperImpl;
import org.jetlinks.pro.property.finance.tax.TaxItemRules;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.crud.query.QueryHelper;
import org.jetlinks.core.trace.MonoTracer;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.*;

/** 项目下发是原子增量操作，重复提交保留现有关系，不移除未勾选项目的关系。 */
@Service
@RequiredArgsConstructor
public class ProjectSubjectService {
    private final FinanceScope scope;
    private final SubjectService subjects;
    private final SubjectCategoryService categories;
    private final ReactiveRepository<SubjectEntity, String> subjectRepository;
    private final ReactiveRepository<ProjectSubjectEntity, String> relations;
    private final ReactiveRepository<StandardEntity, String> standards;
    private final ReactiveRepository<CarryForwardSubjectEntity, String> carrySubjects;

    // 调用方已校验项目权限。保留停用科目供价目表展示，不能按可编辑的科目名称匹配。
    Mono<SubjectEntity> repairSubject(String project) {
        return subjectRepository.createQuery()
                .where("projectId", project).and("builtinCode", "REPAIR_SERVICE").and("deleted", false)
                .fetch().take(2).collectList()
                .filter(rows -> rows.size() == 1)
                .map(rows -> rows.get(0))
                .filterWhen(subject -> relations.createQuery()
                        .where("projectId", project).and("subjectId", subject.getId()).and("deleted", false)
                        .fetch().hasElements())
                .switchIfEmpty(Mono.error(error("setting_subject_unavailable", 409)));
    }

    public Mono<PagerResult<Row>> query(
            String projectId, QueryParamEntity input, String categoryId) {
        return scope.project(projectId, CrudAssetPermission.read).then(list(projectId, input, categoryId));
    }

    private Mono<PagerResult<Row>> list(String projectId, QueryParamEntity input, String categoryId) {
        return categories.descendants(projectId, categoryId)
                .flatMapMany(ids -> {
                    var query = relations.createQuery().where("projectId", projectId).and("deleted", false);
                    if (!ids.isEmpty()) query.in("categoryId", ids);
                    return query.fetch();
                })
                .collectMap(ProjectSubjectEntity::getSubjectId)
                .flatMap(map -> {
                    var query = SubjectService.page(input);
                    if (map.isEmpty()) return Mono.just(PagerResult.of(0, List.<Row>of(), query));
                    query.toNestQuery(nested -> nested.and("deleted", false).and("id", "in", map.keySet()));
                    return QueryHelper.queryPager(query, subjectRepository::createQuery)
                            .map(page -> PagerResult.of(page.getTotal(), page.getData().stream()
                                    .map(subject -> new Row(map.get(subject.getId()), subject)).toList(), query));
                });
    }

    /** 先筛选有效维修标准，再分页科目，避免无关科目占满第一页。 */
    public Mono<PagerResult<Row>> repairSubjects(String project, QueryParamEntity input, String category) {
        return scope.project(project, CrudAssetPermission.read)
                .thenMany(standards.createQuery().where("projectId", project).and("deleted", false)
                        .in("billingMethod", org.jetlinks.pro.property.finance.standard.RepairBillingMode.CODES).fetch())
                .filter(row -> "EFFECTIVE".equals(org.jetlinks.pro.property.finance.standard.StandardRules
                        .effectiveStatus(row, java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")))))
                .map(StandardEntity::getSubjectId).distinct().collectList()
                .flatMap(ids -> {
                    if (ids.isEmpty()) return Mono.just(PagerResult.of(0, List.<Row>of(), SubjectService.page(input)));
                    input.toNestQuery(q -> q.and("enabled", true).in("id", ids));
                    return list(project, input, category);
                });
    }

    public Mono<Options> options(String projectId) {
        return categories.list(projectId).collectList()
                .flatMap(rows -> relations.createQuery().where("projectId", projectId).and("deleted", false)
                        .fetch().map(ProjectSubjectEntity::getSubjectId).collectList()
                        .map(issued -> new Options(rows, issued)));
    }

    public Mono<Row> detail(String projectId, String id) {
        return scope.project(projectId, CrudAssetPermission.read)
                .then(relation(projectId, id, false))
                .flatMap(
                        relation ->
                                subjects.subject(relation.getSubjectId(), false)
                                        .map(subject -> new Row(relation, subject)));
    }

    @Transactional
    public Mono<Void> editBuiltin(String project, String id, BuiltinEdit edit) {
        if (edit == null || edit.name() == null || edit.name().isBlank() || edit.name().trim().length() > 100
                || edit.enabled() == null || edit.version() == null
                || (edit.remark() != null && edit.remark().length() > 250))
            return Mono.error(error("subject_invalid", 400));
        String name = edit.name().trim();
        return scope.project(project, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> relation(project, id, false)
                        .flatMap(link -> subjects.subject(link.getSubjectId(), true))
                        .filter(item -> project.equals(item.getProjectId()) && item.getOrganizationId() == null)
                        .switchIfEmpty(Mono.error(error("project_subject_not_found", 404)))
                        .flatMap(item -> relation(project, id, true).then(Mono.defer(() -> {
                            var update = audit(subjectRepository.createUpdate(), auth, edit.version())
                                    .set("name", name).set("nameKey", name).set("enabled", edit.enabled());
                            if (edit.remark() == null) update.setNull("remark");
                            else update.set("remark", edit.remark().trim());
                            return update.where("id", item.getId()).and("projectId", project)
                                    .and("version", edit.version()).and("deleted", false).execute()
                                    .flatMap(SubjectService::changed)
                                    .then(standards.createUpdate().set("subjectName", name).where("projectId", project)
                                            .and("subjectId", item.getId()).and("deleted", false).execute()).then();
                        }))))
                .onErrorMap(SubjectService::duplicate);
    }

    public record BuiltinEdit(String name, Boolean enabled, String remark, Long version) {}

    @Transactional
    public Mono<IssueResult> issue(IssueInput input) {
        if (input == null || input.rows() == null || input.rows().isEmpty() || input.rows().size() > 20000)
            return Mono.error(error("subject_issue_invalid", 400));
        var targets = new TreeMap<String, Map<String, String>>();
        var locks = new TreeMap<String, Set<String>>();
        for (var row : input.rows()) {
            if (row == null || invalid(row.subjectId()) || invalid(row.projectId()) || invalid(row.categoryId()))
                return Mono.error(error("subject_issue_invalid", 400));
            var previous = targets.computeIfAbsent(row.subjectId(), key -> new TreeMap<>())
                    .put(row.projectId(), row.categoryId());
            if (previous != null && !previous.equals(row.categoryId()))
                return Mono.error(error("subject_issue_invalid", 400));
            locks.computeIfAbsent(row.projectId(), key -> new TreeSet<>()).add(row.categoryId());
        }
        if (targets.size() > 200 || locks.size() > 100)
            return Mono.error(error("subject_issue_invalid", 400));
        return scope.authenticated().flatMap(auth -> Flux.fromIterable(locks.keySet())
                .concatMap(project -> scope.project(project, CrudAssetPermission.save))
                .thenMany(Flux.fromIterable(locks.entrySet()))
                .concatMap(entry -> Flux.fromIterable(entry.getValue())
                        .concatMap(id -> categories.category(entry.getKey(), id, true)))
                .thenMany(Flux.fromIterable(targets.keySet()))
                .concatMap(id -> subjects.subject(id, true)
                        .filter(subject -> subject.getProjectId() == null && subject.getOrganizationId() != null)
                        .switchIfEmpty(Mono.error(error("subject_issue_invalid", 400)))
                        .flatMap(subject -> scope.distribution(subject.getOrganizationId(), targets.get(id).keySet())
                                .thenReturn(subject)))
                .collectList()
                .flatMapMany(locked -> Flux.fromIterable(locked)
                        .concatMap(subject -> Flux.fromIterable(targets.get(subject.getId()).entrySet())
                                .concatMap(entry -> bind(entry.getKey(), subject.getId(), entry.getValue(), auth))))
                .collectList().map(values -> {
                    long created = values.stream().filter(Boolean::booleanValue).count();
                    return new IssueResult(created, values.size() - created);
                }))
                .onErrorMap(SubjectService::duplicate)
                .as(MonoTracer.create("/property/finance/subject/issue"));
    }

    private static boolean invalid(String value) {
        return value == null || value.isBlank() || value.length() > 64;
    }

    private Mono<Boolean> bind(String projectId, String subjectId, String categoryId, Authentication auth) {
        return relations
                .createQuery()
                .where("projectId", projectId)
                .and("subjectId", subjectId)
                .fetchOne()
                .flatMap(
                        old -> {
                            if (!old.getDeleted()) return Mono.just(false);
                            return audit(relations.createUpdate(), auth, old.getVersion())
                                    .set("deleted", false).set("invoiceEnabled", false)
                                    .set("categoryId", categoryId)
                                        .setNull("companyId").setNull("taxItemId").setNull("taxSnapshotJson")
                                    .setNull("deletedTime")
                                    .where("id", old.getId())
                                    .and("version", old.getVersion())
                                    .execute()
                                    .flatMap(SubjectService::changed)
                                    .thenReturn(true);
                        })
                .switchIfEmpty(
                        Mono.defer(
                                () -> {
                                    var relation = new ProjectSubjectEntity();
                                    relation.setId(UUID.randomUUID().toString());
                                    init(relation, auth);
                                    relation.setInvoiceEnabled(false);
                                    relation.setProjectId(projectId);
                                    relation.setCategoryId(categoryId);
                                    relation.setSubjectId(subjectId);
                                    return relations.insert(relation).thenReturn(true);
                                }));
    }

    @Transactional
    public Mono<Void> delete(String projectId, String id, long version) {
        return scope.project(projectId, CrudAssetPermission.save)
                .then(scope.authenticated())
                .flatMap(
                        auth ->
                                relation(projectId, id, false)
                                        .flatMap(
                                                selected -> subjects.subject(selected.getSubjectId(), true)
                                                        .flatMap(subject -> subject.getBuiltinCode() != null || selected.getBuiltinCode() != null
                                                                ? Mono.error(error("builtin_delete", 409))
                                                                : relation(projectId, id, true)))
                                        .flatMap(
                                                selected -> {
                                                    if (selected.getVersion() != version)
                                                        return Mono.error(
                                                                error("version_conflict", 409));
                                                    // 标准保存方同样先锁科目和稳定项目关系，引用检查失败直接传播。
                                                    return carrySubjects
                                                            .createQuery()
                                                            .where("projectId", projectId)
                                                            .and(
                                                                    "subjectId",
                                                                    selected.getSubjectId())
                                                            .and("deleted", false)
                                                            .count()
                                                            .flatMap(
                                                                    count ->
                                                                            count > 0
                                                                                    ? Mono.error(
                                                                                            error(
                                                                                                    "project_subject_referenced",
                                                                                                    409))
                                                                                    : Mono.empty())
                                                            .then(
                                                                    standards
                                                                            .createQuery()
                                                                            .where(
                                                                                    "projectId",
                                                                                    projectId)
                                                                            .and(
                                                                                    "subjectId",
                                                                                    selected
                                                                                            .getSubjectId())
                                                                            .and("deleted", false)
                                                                            .count()
                                                                            .flatMap(
                                                                                    count ->
                                                                                            count
                                                                                                            > 0
                                                                                                    ? Mono
                                                                                                            .error(
                                                                                                                    error(
                                                                                                                            "project_subject_referenced",
                                                                                                                            409))
                                                                                                    : Mono
                                                                                                            .empty()))
                                                            .then(
                                                                    audit(
                                                                                    relations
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
                                                                                            ::changed));
                                                }))
                .as(MonoTracer.create("/property/finance/project-subject/delete"));
    }

    Mono<ProjectSubjectEntity> relation(String projectId, String id, boolean lock) {
        var query = new QueryParamEntity();
        query.setForUpdate(lock);
        return relations
                .createQuery()
                .setParam(query)
                .where("id", id)
                .and("projectId", projectId)
                .and("deleted", false)
                .fetchOne()
                .switchIfEmpty(Mono.error(error("project_subject_not_found", 404)));
    }

    private final TaxItemService taxes;
    private final ReactiveRepository<HouseSettingEntity, String> settings;

    public record TaxBinding(List<SubjectService.VersionedId> rows, Boolean invoiceEnabled,
                             String companyId, String taxItemId) {}

    @Transactional
    public Mono<Void> configure(String project, TaxBinding input) {
        if (input == null || input.rows() == null || input.rows().isEmpty() || input.rows().size() > 200
                || input.invoiceEnabled() == null || input.rows().stream().anyMatch(r -> r == null
                || r.id() == null || r.id().isBlank() || r.version() == null || r.version() < 0)
                || input.rows().stream().map(SubjectService.VersionedId::id).distinct().count() != input.rows().size())
            return Mono.error(error("subject_batch_invalid", 400));
        if (input.invoiceEnabled() && (input.companyId() == null || input.companyId().isBlank()
                || input.taxItemId() == null || input.taxItemId().isBlank()))
            return Mono.error(error("tax_unavailable", 400));
        Mono<Optional<TaxSource>> selected = !input.invoiceEnabled() ? Mono.just(Optional.empty())
                : taxes.related(project, input.companyId(), true)
                    .flatMap(company -> taxes.item(input.taxItemId(), true)
                        .filter(item -> company.getId().equals(item.getCompanyId()) && Boolean.TRUE.equals(item.getEnabled()))
                        .switchIfEmpty(Mono.error(error("tax_unavailable", 409)))
                        .map(item -> Optional.of(new TaxSource(company, item))));
        return scope.project(project, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> selected.flatMap(source -> Flux.fromIterable(input.rows())
                        .sort(Comparator.comparing(SubjectService.VersionedId::id))
                        .concatMap(row -> relation(project, row.id(), true)
                                .flatMap(current -> saveBinding(current, row.version(), auth, source.orElse(null))))
                        .then()));
    }

    private Mono<Void> saveBinding(ProjectSubjectEntity row, long version, Authentication auth, TaxSource source) {
        if (row.getVersion() != version) return Mono.error(error("version_conflict", 409));
        var update = audit(relations.createUpdate(), auth, version).set("invoiceEnabled", source != null);
        var projection = standards.createUpdate();
        String snapshot = source == null ? null : taxSnapshot(source);
        for (var target : List.of(update, projection)) {
            if (source == null) target.setNull("companyId").setNull("taxItemId").setNull("taxSnapshotJson");
            else target.set("companyId", source.company().getId()).set("taxItemId", source.tax().getId())
                    .set("taxSnapshotJson", snapshot);
        }
        // 同步在用的计费来源，既有应收、收款、票据快照不参与更新。
        return update.where("id", row.getId()).and("version", version).and("deleted", false)
                .execute().flatMap(SubjectService::changed)
                .then(projection.where("projectId", row.getProjectId()).and("subjectId", row.getSubjectId())
                        .and("deleted", false).execute())
                .thenMany(settings.createQuery().where("projectId", row.getProjectId())
                        .and("subjectId", row.getSubjectId()).and("deleted", false).fetch())
                .concatMap(setting -> {
                    var frozen = JSON.parseObject(setting.getSnapshotJson());
                    var standard = frozen.getJSONObject("standard");
                    if (standard == null) return Mono.error(error("standard_subject_unavailable", 409));
                    standard.put("companyId", source == null ? null : source.company().getId());
                    standard.put("taxItemId", source == null ? null : source.tax().getId());
                    standard.put("taxSnapshotJson", snapshot);
                    return settings.createUpdate().set("snapshotJson", frozen.toJSONString())
                            .where("id", setting.getId()).and("version", setting.getVersion())
                            .and("snapshotJson", setting.getSnapshotJson()).execute().flatMap(SubjectService::changed);
                }).then();
    }

    private record TaxSource(FinanceCompanyEntity company, TaxItemEntity tax) {}

    static String snapshot(FinanceCompanyEntity company, TaxItemEntity item) {
        return taxSnapshot(new TaxSource(company, item));
    }

    private static String taxSnapshot(TaxSource source) {
        var tax = source.tax();
        var snapshot = new LinkedHashMap<String, Object>();
        var wrapper = new BeanWrapperImpl(tax);
        for (String field : TaxItemRules.FIELDS.keySet())
            snapshot.put(field, wrapper.getPropertyValue(field));
        snapshot.put("taxItemId", tax.getId());
        snapshot.put("companyId", source.company().getId());
        snapshot.put("companyName", source.company().getCompanyName());
        snapshot.put("sellerTaxNum", source.company().getTaxNumber());
        snapshot.put("taxItemVersion", tax.getVersion());
        snapshot.put("companyVersion", source.company().getVersion());
        snapshot.put("taxRate", tax.getTaxRate().toPlainString());
        snapshot.put("price", tax.getPrice() == null ? null : tax.getPrice().toPlainString());
        snapshot.put("includingTaxFlag", tax.getIncludingTaxFlag());
        snapshot.put("favouredPolicyFlag", tax.getFavouredPolicyFlag());
        return JSON.toJSONString(snapshot);
    }

    public record Assignment(String projectId, String subjectId, String categoryId) {}

    public record IssueInput(List<Assignment> rows) {}

    public record Options(List<SubjectCategoryEntity> categories, List<String> issued) {}

    public record IssueResult(long created, long retained) {}

    public record Row(ProjectSubjectEntity relation, SubjectEntity subject) {
        public Row {
            subject = relation.projectView(subject);
        }
    }
}
