package org.jetlinks.pro.patrol.service;

import lombok.AllArgsConstructor;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder;
import org.hswebframework.web.exception.BusinessException;
import org.hswebframework.web.exception.NotFoundException;
import org.jetlinks.core.trace.FluxTracer;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.patrol.asset.PatrolAssetType;
import org.jetlinks.pro.patrol.domain.RuleEngine;
import org.jetlinks.pro.patrol.entity.PatrolGenerationEntity;
import org.jetlinks.pro.patrol.entity.PatrolPlanEntity;
import org.jetlinks.pro.patrol.entity.PatrolPointEntity;
import org.jetlinks.pro.patrol.entity.PatrolRole;
import org.jetlinks.pro.patrol.entity.PatrolStandardEntity;
import org.jetlinks.pro.patrol.entity.PatrolTaskEntity;
import org.jetlinks.pro.patrol.integration.PatrolProjectContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.TreeMap;

/** 预览无副作用；批量 INSERT，数据库主键负责多节点防重，不用 upsert 覆盖已有任务。 */
@Service
@AllArgsConstructor
public class PatrolTaskGenerator {
    private final PatrolPlanService plans;
    private final PatrolPointService points;
    private final PatrolRoleService roles;
    private final PatrolStandardService standards;
    private final PatrolTaskService tasks;
    private final PatrolLevelService levels;
    private final PatrolCategoryService categories;
    private final ReactiveRepository<PatrolGenerationEntity, String> generations;
    private final TransactionalOperator transaction;
    private final PatrolSchemeService schemes;

    private enum Mode {
        single, batch, scheduled
    }

    private record InspectionSource(List<PatrolStandardEntity.CheckItem> items, Integer checkInRange,
                                    String schemeName) {}


    public Flux<PatrolTaskEntity> preview(String planId, LocalDate day) {
        return AssetsHolder.assertPermission(
                        PatrolAssetType.patrolPlan, planId, CrudAssetPermission.read)
                .then(plans.findById(planId).switchIfEmpty(Mono.error(NotFoundException::new)))
                .flatMapMany(plan -> resolve(plan, day, Mode.single).flatMapMany(source -> expand(plan, day, Mode.single, source)));
    }

    public Flux<PatrolTaskEntity> generate(String planId, LocalDate day) {
        String generationId = groupId(planId, day);
        return AssetsHolder.assertPermission(
                        PatrolAssetType.patrolPlan, planId, CrudAssetPermission.save)
                .then(getOrCreateGeneration(planId, day, generationId))
                .flatMapMany(Flux::fromIterable)
                .as(
                        FluxTracer.create(
                                "/patrol/tasks/generate",
                                builder -> builder.setAttribute("planId", planId)));
    }

    /** 手动批量入口沿用请求身份，不调用绕过用户权限的后台定时入口。 */
    public Flux<PatrolTaskEntity> generate(LocalDate day) {
        return PatrolProjectContext.current().flatMapMany(context -> {
            var candidates = plans.generationCandidates(day)
                    .and(PatrolPlanEntity::getScopeKey, context.scopeKey())
                    .fetch()
                    .filter(plan -> context.canUse(plan.getProjectId()));
            // 按200条分批校验计划save权限，再串行生成；无权计划不参与，避免全量收集与逐条远程鉴权。
            return candidates.buffer(200)
                    .concatMap(batch -> AssetsHolder.filterAssets(Flux.fromIterable(batch),
                            PatrolAssetType.patrolPlan, PatrolPlanEntity::getId, CrudAssetPermission.save), 1)
                    .concatMap(plan -> getOrCreateGeneration(plan.getId(), day, groupId(plan.getId(), day), Mode.batch)
                            .flatMapMany(Flux::fromIterable), 1);
        }).as(FluxTracer.create("/patrol/tasks/generate-batch",
                builder -> builder.setAttribute("date", day.toString())));
    }

    /** 仅供服务自有定时器使用；按已保存计划生成，不从业务范围键推导或伪造平台租户上下文。 */
    Mono<Void> generateScheduled(PatrolPlanEntity plan, LocalDate day) {
        return getOrCreateGeneration(plan.getId(), day, groupId(plan.getId(), day), Mode.scheduled).then();
    }

    private Mono<List<PatrolTaskEntity>> getOrCreateGeneration(
            String planId, LocalDate day, String id) {
        return getOrCreateGeneration(planId, day, id, Mode.single);
    }

    private Mono<List<PatrolTaskEntity>> getOrCreateGeneration(
            String planId, LocalDate day, String id, Mode mode) {
        Mono<List<PatrolTaskEntity>> create =
                Mono.defer(() -> createGeneration(planId, day, id, mode))
                        .as(transaction::transactional)
                        // 冲突事务整体回滚后再读取已提交的封印与任务。
                        .onErrorResume(
                                DatabaseConflicts::isDuplicateKey,
                                error ->
                                        generations
                                                .findById(id)
                                                .switchIfEmpty(Mono.error(error))
                                                .flatMap(marker -> loadGenerated(planId, day)));
        return generations
                .findById(id)
                .flatMap(marker -> loadGenerated(planId, day))
                .switchIfEmpty(create);
    }

    private Mono<List<PatrolTaskEntity>> loadGenerated(String planId, LocalDate day) {
        return tasks.createQuery()
                .where(PatrolTaskEntity::getTaskGroupId, groupId(planId, day))
                .orderBy(SortOrder.asc(PatrolTaskEntity::getStartTime))
                .fetch()
                .take(3000)
                .collectList();
    }

    private Mono<List<PatrolTaskEntity>> createGeneration(String planId, LocalDate day, String id, Mode mode) {
        // 先固定快照，再将组封印与全部物理时段原子写入；主键冲突整笔回滚。
        return plans.findById(planId).switchIfEmpty(Mono.error(NotFoundException::new))
                .flatMap(plan -> resolve(plan, day, mode)
                        .flatMap(source -> expand(plan, day, mode, source).collectList()
                                .flatMap(rows -> persistSeal(plan, day, id, source, rows))));
    }

    private Mono<List<PatrolTaskEntity>> persistSeal(PatrolPlanEntity plan, LocalDate day, String id,
                                                     InspectionSource source, List<PatrolTaskEntity> rows) {
        var group = new PatrolGenerationEntity();
        group.setId(id);
        group.setPlanId(plan.getId());
        group.setProjectId(plan.getProjectId());
        group.setProjectName(plan.getProjectName());
        group.setBusinessDate(day.toString());
        group.setBelongDate(day.toString());
        group.setName(plan.getName());
        group.setPointId(plan.getPointId());
        group.setRoleId(plan.getRoleId());
        group.setRuleVersion(ruleVersion(plan, source));
        group.setPeriodCount(rows.size());
        group.setRequiredCount(rows.stream().mapToInt(PatrolTaskEntity::getRequiredCount).sum());
        if (!rows.isEmpty()) {
            group.setPointName(rows.get(0).getPointName());
            group.setRoleName(rows.get(0).getRoleName());
            group.setStartTime(rows.get(0).getStartTime());
            group.setEndTime(rows.get(rows.size() - 1).getEndTime());
        }
        return generations.insert(group)
                .then(rows.isEmpty() ? Mono.just(rows) : tasks.insertBatch(Mono.just(rows)).thenReturn(rows));
    }

    /** 等级是可复用规则源；每次新日期生成固定快照，不修改已生成组。 */
    private Mono<PatrolPlanEntity> resolveRule(PatrolPlanEntity plan) {
        if (plan.getLevelId() == null || plan.getLevelId().isBlank()) return Mono.just(plan);
        return levels.findById(plan.getLevelId())
                .filter(level -> level.isEnabled() && level.getScopeKey().equals(plan.getScopeKey()))
                .switchIfEmpty(Mono.error(new BusinessException("error.patrol.reference.unavailable")))
                .map(level -> { plan.setRule(level.getRule()); plan.setLevelName(level.getName()); return plan; });
    }

    /** 指派计划 ID 是稳定业务身份，规则版本只作快照，不参与重跑唯一键。 */
    static String groupId(String planId, LocalDate day) {
        return UUID.nameUUIDFromBytes((planId + "|" + day).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String ruleVersion(PatrolPlanEntity plan, InspectionSource source) {
        var rule = plan.getRule();
        String snapshot = "v2-configured-period|" + plan.getLevelId() + "|" + plan.getPointId() + "|" + plan.getCategoryId() + "|" + plan.getRoleId() + "|"
                + plan.getStandardId() + "|" + plan.getRosterPolicy() + "|" + rule.cooldownMinutes()
                + "|" + new TreeMap<>(rule.weekly()) + "|" + new TreeMap<>(rule.dates());
        if (plan.getSchemeId() != null)
            snapshot += "|" + plan.getSchemeId() + "|" + source.schemeName() + "|" + source.items();
        return UUID.nameUUIDFromBytes(snapshot.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** 每个首次生成日统一解析一份频次和检查题快照；既有封印在此之前已短路。 */
    private Mono<InspectionSource> resolve(PatrolPlanEntity plan, LocalDate day, Mode mode) {
        if (!plan.isEnabled()
                || (plan.getEffectiveFrom() != null && day.isBefore(plan.getEffectiveFrom()))
                || (plan.getEffectiveTo() != null && day.isAfter(plan.getEffectiveTo())))
            return Mono.error(new BusinessException("error.patrol.plan.inactive"));
        if (plan.getSchemeId() != null) {
            return schemes.findById(plan.getSchemeId())
                    .filter(scheme -> Objects.equals(plan.getScopeKey(), scheme.getScopeKey())
                            && Objects.equals(plan.getProjectId(), scheme.getProjectId()))
                    .switchIfEmpty(Mono.error(new BusinessException("error.patrol.reference.unavailable")))
                    .flatMap(scheme -> {
                        // 停用不生成封印，以便以后恢复；批量和定时入口跳过，不影响其他任务。
                        if (!scheme.isEnabled()) return mode == Mode.single
                                ? Mono.error(new BusinessException("error.patrol.plan.inactive")) : Mono.empty();
                        plan.setRule(scheme.getRule());
                        return Mono.just(new InspectionSource(scheme.getItems(), null, scheme.getName()));
                    });
        }
        return resolveRule(plan).flatMap(resolved -> {
            if (resolved.getStandardId() == null || resolved.getRule() == null)
                return Mono.error(new BusinessException("error.patrol.plan.inactive"));
            return standards.findById(resolved.getStandardId())
                    .filter(PatrolStandardEntity::isEnabled)
                    .switchIfEmpty(Mono.error(new BusinessException("error.patrol.reference.unavailable")))
                    .map(standard -> new InspectionSource(standard.getItems(), standard.getCheckInRange(), null));
        });
    }

    private Flux<PatrolTaskEntity> expand(PatrolPlanEntity plan, LocalDate day, Mode mode, InspectionSource source) {
        // 权限只控制计划入口，关联对象由保存计划时确定的同应用关系保证。
        Mono<Void> roleCheck = plan.getRoleId().isBlank()
                ? Mono.fromRunnable(() -> plan.setRoleName(""))
                : (mode == Mode.scheduled ? scheduledRole(plan) : roles.findById(plan.getRoleId()))
                        .filter(PatrolRole::isEnabled)
                        .switchIfEmpty(Mono.error(new BusinessException("error.patrol.reference.unavailable")))
                        .doOnNext(role -> plan.setRoleName(role.getName())).then();
        return roleCheck.then(points.findById(plan.getPointId()))
                .switchIfEmpty(Mono.error(new BusinessException("error.patrol.reference.unavailable")))
                .flatMapMany(point -> {
                    String categoryId = plan.getCategoryId() == null ? point.getCategoryId() : plan.getCategoryId();
                    if (!point.isEnabled() || !point.getCategoryIds().contains(categoryId))
                        return Flux.error(new BusinessException("error.patrol.reference.unavailable"));
                    String version = ruleVersion(plan, source);
                    return categories.findById(categoryId).map(category -> category.getName()).defaultIfEmpty("")
                            .flatMapMany(categoryName -> Flux.fromIterable(RuleEngine.expand(
                                            plan.getRule(), day, ZoneId.of("Asia/Shanghai")))
                                    .index().map(indexed -> toTask(plan, point, source,
                                            indexed.getT2(), indexed.getT1().intValue() + 1, categoryName, version)));
                });
    }

    /** 后台仅使用保存指派时验证的角色身份快照；执行入口始终复核本人实时应用角色。 */
    private Mono<PatrolRole> scheduledRole(PatrolPlanEntity plan) {
        if (plan.getRoleId() == null || plan.getRoleName() == null)
            return Mono.error(new BusinessException("error.patrol.reference.unavailable"));
        var role = new PatrolRole();
        role.setId(plan.getRoleId());
        role.setName(plan.getRoleName());
        role.setEnabled(true);
        return Mono.just(role);
    }

    private PatrolTaskEntity toTask(
            PatrolPlanEntity plan,
            PatrolPointEntity point,
            InspectionSource source,
            RuleEngine.Occurrence occurrence, int periodNo, String categoryName, String version) {
        var task = new PatrolTaskEntity();
        task.setId(
                UUID.nameUUIDFromBytes(
                                (plan.getId() + "|" + occurrence.start().toEpochMilli())
                                        .getBytes(StandardCharsets.UTF_8))
                        .toString());
        task.setTaskGroupId(groupId(plan.getId(), occurrence.businessDate()));
        task.setBelongDate(occurrence.businessDate().toString());
        task.setPeriodNo(periodNo);
        task.setRuleVersion(version);
        task.setPlanId(plan.getId());
        task.setProjectId(plan.getProjectId());
        task.setProjectName(plan.getProjectName());
        task.setName(plan.getName());
        task.setPointId(point.getId());
        task.setPointName(point.getName());
        task.setCategoryId(plan.getCategoryId() == null ? point.getCategoryId() : plan.getCategoryId());
        task.setCategoryName(categoryName);
        task.setLevelId(plan.getLevelId());
        task.setLevelName(plan.getLevelName());
        task.setSchemeId(plan.getSchemeId());
        task.setSchemeName(source.schemeName());
        task.setRoleId(plan.getRoleId());
        task.setRoleName(plan.getRoleName());
        task.setBusinessDate(occurrence.businessDate().toString());
        task.setStartTime(occurrence.start().toEpochMilli());
        task.setEndTime(occurrence.end().toEpochMilli());
        task.setRequiredCount(occurrence.requiredCount());
        task.setCooldownMinutes(occurrence.cooldownMinutes());
        task.setRosterPolicy(plan.getRosterPolicy());
        task.setStandardSnapshot(List.copyOf(source.items()));
        task.setLocationReference(org.jetlinks.pro.patrol.entity.PatrolLocation.reference(point, source.checkInRange()));
        task.setCreateTime(System.currentTimeMillis());
        return task;
    }
}
