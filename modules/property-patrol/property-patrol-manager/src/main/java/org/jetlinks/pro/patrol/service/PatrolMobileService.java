package org.jetlinks.pro.patrol.service;

import lombok.AllArgsConstructor;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.authorization.ReactiveAuthenticationHolder;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.core.trace.MonoTracer;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.patrol.asset.PatrolAssetType;
import org.jetlinks.pro.patrol.entity.PatrolExecutionEntity;
import org.jetlinks.pro.patrol.entity.PatrolTaskEntity;
import org.jetlinks.pro.patrol.integration.PatrolProjectContext;
import org.jetlinks.pro.patrol.integration.PatrolScope;
import org.jetlinks.pro.patrol.integration.SaasPersonDirectory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** 手机端只读业务编排；AssetsHolder 决定计划范围，当前成员及岗位决定“我的任务”。 */
@Service
@AllArgsConstructor
public class PatrolMobileService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int LIMIT = 1000;
    private final PatrolScope scope;
    private final SaasPersonDirectory people;
    private final PatrolTaskService tasks;
    private final PatrolPointService points;
    private final PatrolExecutionService executions;
    private final PatrolExecutionWorkflow workflow;

    public record MobileTask(PatrolTaskEntity task, boolean executable, String reason) {}

    public record Workbench(long pendingPoints, long dueExpected, long dueCompleted) {}

    public Mono<Workbench> workbench() {
        return Mono.defer(() -> workbench(Instant.now()));
    }

    Mono<Workbench> workbench(Instant now) {
        var date = now.atZone(ZONE).toLocalDate();
        return PatrolProjectContext.current().flatMap(projects -> {
            var project = projects.projectForWrite(null);
            return tasks(date).flatMap(today -> {
                long pending = today.stream().map(MobileTask::task)
                        .filter(task -> project.equals(task.getProjectId()))
                        .filter(task -> task.getEndTime() > now.toEpochMilli())
                        .filter(task -> task.getCompletedCount() < task.getRequiredCount())
                        .map(PatrolTaskEntity::getPointId).distinct().count();
                // 月度项目指标采用与巡更总览相同的归属日和已截止应巡次数。
                var query = QueryParamEntity.newQuery()
                        .is("projectId", project)
                        .nest(dates -> dates
                                .nest().gte("belongDate", date.withDayOfMonth(1).toString())
                                .lte("belongDate", date.toString()).end()
                                .orNest().isNull("belongDate").gte("businessDate", date.withDayOfMonth(1).toString())
                                .lte("businessDate", date.toString()).end())
                        .lte("endTime", now.toEpochMilli())
                        .getParam();
                query.setIncludes(java.util.Set.of("requiredCount", "completedCount"));
                query.setPaging(false);
                return authorizedFactQuery(projects.scopeKey(), query)
                        .flatMapMany(tasks::query)
                        .reduce(new Workbench(pending, 0, 0), (total, task) -> {
                            int required = Math.max(0, task.getRequiredCount());
                            int completed = Math.max(0, Math.min(required, task.getCompletedCount()));
                            return new Workbench(pending, total.dueExpected() + required,
                                    total.dueCompleted() + completed);
                        });
            });
        });
    }

    public Mono<List<MobileTask>> tasks(LocalDate date) {
        return tasks(date, true);
    }

    /** 任务仍在有权访问的计划内查询，并附上角色与排班资格预检结果。 */
    public Mono<List<MobileTask>> tasks(LocalDate date, boolean mine) {
        return ReactiveAuthenticationHolder.get().flatMap(auth -> scope.current().flatMap(current ->
                people.assertMembers(List.of(auth.getUser().getId()))
                    .then(taskRows(current.key(), date))
                    .flatMapMany(rows -> workflow.listEligibility(rows, auth.getUser().getId(), Instant.now())
                            .flatMapMany(check -> Flux.fromIterable(rows)
                                    .flatMapSequential(task -> inspect(task, check.apply(task), mine), 8)))
                    .collectList()
                    .flatMap(rows -> {
                        // 旧任务补充已授权任务关联点位，批量读取，避免逐任务查询。
                        var ids = rows.stream().filter(row -> row.task().getLocationReference() == null)
                                .map(row -> row.task().getPointId()).distinct().toList();
                        if (ids.isEmpty()) return Mono.just(rows);
                        return points.findById(ids).collectMap(point -> point.getId())
                                .map(index -> {
                                    for (var row : rows) if (row.task().getLocationReference() == null) {
                                        var point = index.get(row.task().getPointId());
                                        if (point != null) row.task().setLocationReference(
                                                org.jetlinks.pro.patrol.entity.PatrolLocation.reference(point, null));
                                    }
                                    return rows;
                                });
                    })))
                .as(MonoTracer.create("/patrol/mobile/tasks"));
    }

    /** NFC编码仅收窄已经过项目、资产和员工资格校验的任务；不能凭卡号读取其他点位。 */
    public Mono<List<MobileTask>> tasks(LocalDate date, boolean mine, String nfcCode) {
        if (nfcCode == null) return tasks(date, mine);
        String code = nfcCode.trim();
        if (code.isEmpty() || code.length() > 128) return Mono.error(new BusinessException("error.patrol.nfc_invalid", 400));
        return tasks(date, mine).flatMap(rows -> {
            var ids = rows.stream().map(row -> row.task().getPointId()).distinct().toList();
            if (ids.isEmpty()) return Mono.just(List.of());
            return points.findById(ids)
                    .filter(point -> code.equals(point.getNfcCode()))
                    .map(point -> point.getId()).collectList()
                    .map(matched -> rows.stream().filter(row -> matched.contains(row.task().getPointId())).toList());
        });
    }

    private Mono<QueryParamEntity> authorizedFactQuery(String scopeKey, QueryParamEntity query) {
        var planScope = QueryParamEntity.newQuery().and("scopeKey", scopeKey).getParam();
        query.toNestQuery().and("planId", "patrol-project-patrolPlan", planScope.getTerms());
        // 直接向事实的 planId 注入授权，与应用范围并列；嵌套同种计划子查询会遮蔽关联别名。
        return AssetsHolder.injectQueryParam(query, PatrolAssetType.patrolPlan, "planId");
    }

    private Mono<List<PatrolTaskEntity>> taskRows(String scopeKey, LocalDate date) {
        var query = QueryParamEntity.newQuery()
            .lt("startTime", date.plusDays(1).atStartOfDay(ZONE).toInstant().toEpochMilli())
            .gt("endTime", date.atStartOfDay(ZONE).toInstant().toEpochMilli())
            .orderByAsc("startTime").orderByAsc("id").getParam();
        query.setPaging(true);
        query.setPageIndex(0);
        query.setPageSize(LIMIT + 1);
        // 授权计划作为数据库子查询；数量限制只检查当天任务，不受无关历史计划数量影响。
        return authorizedFactQuery(scopeKey, query)
            .flatMap(authorized -> tasks.query(authorized).take(LIMIT + 1L).collectList())
            .flatMap(rows -> rows.size() > LIMIT ? Mono.error(tooMany()) : Mono.just(rows));
    }

    private Mono<MobileTask> inspect(PatrolTaskEntity task, Mono<String> eligibility, boolean mine) {
        return eligibility
            .map(key -> new MobileTask(task, true, ""))
            .onErrorResume(BusinessException.class, error ->
                // 原因是客户端契约，不能使用受当前语言影响的异常展示文本。
                mine && "error.patrol.execution.unassigned".equals(error.getI18nCode()) ? Mono.empty()
                    : Mono.just(new MobileTask(task, false, error.getI18nCode())));
    }

    public Mono<PagerResult<PatrolExecutionEntity>> history(QueryParamEntity request) {
        var query = request.clone();
        query.setPaging(true);
        query.setPageIndex(Math.max(0, query.getPageIndex()));
        query.setPageSize(Math.max(1, Math.min(50, query.getPageSize())));
        return ReactiveAuthenticationHolder.get().flatMap(auth -> scope.current().flatMap(current ->
            people.assertMembers(List.of(auth.getUser().getId()))
                .then(Mono.defer(() -> {
                    query.toNestQuery().and("userId", auth.getUser().getId());
                    return authorizedFactQuery(current.key(), query).flatMap(executions::queryPager);
                }))));
    }

    private BusinessException tooMany() { return new BusinessException("error.patrol.mobile.too_many"); }
}
