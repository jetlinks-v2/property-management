package org.jetlinks.pro.patrol.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.executor.wrapper.ResultWrappers;
import org.hswebframework.ezorm.rdb.operator.dml.query.SelectColumn;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.exception.BusinessException;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.exception.NotFoundException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.patrol.integration.PatrolProjectContext;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairSource;
import org.jetlinks.pro.patrol.asset.PatrolAssetType;
import org.jetlinks.pro.patrol.entity.PatrolExecutionEntity;
import org.jetlinks.pro.patrol.entity.PatrolStandardEntity;
import org.jetlinks.pro.patrol.integration.PatrolScope;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.jetlinks.pro.patrol.entity.PatrolExecutionEntity.CheckResult.fail;

/** 按打卡执行记录分页，失败检查项的名称取当时的快照。 */
@Service
@RequiredArgsConstructor
public class PatrolAnomalyService implements PatrolRepairSource {
    private static final int EXPORT_LIMIT = 5000;
    private final PatrolExecutionService executions;
    private final PatrolScope scope;

    public enum Status { pending, transferred }

    public record Filter(String point, LocalDate from, LocalDate to, Status status) {}

    public record Row(String id, String projectId, String projectName, String belongDate,
                      String pointName, String categoryName, String userName, String roleName,
                      Long checkedAt, List<String> items, String repairOrderNumber) {}

    public record Totals(long total, long pending, long transferred, long points) {}

    public Mono<PagerResult<Row>> page(Filter filter, int pageIndex, int pageSize) {
        var query = ordered(filter);
        query.setPageIndex(Math.max(0, pageIndex));
        query.setPageSize(Math.min(100, Math.max(1, pageSize)));
        return authorize(query).flatMap(executions::queryPager).map(page ->
                PagerResult.of(page.getTotal(), page.getData().stream().map(PatrolAnomalyService::row).toList(), query));
    }

    public Mono<List<Row>> exportRows(Filter filter) {
        var query = ordered(filter);
        query.setPaging(true);
        query.setPageIndex(0);
        query.setPageSize(EXPORT_LIMIT + 1);
        return authorize(query).flatMapMany(executions::query)
                .map(PatrolAnomalyService::row).collectList().flatMap(rows -> rows.size() > EXPORT_LIMIT
                        ? Mono.error(new BusinessException("error.patrol.anomaly_export_limit", 400))
                        : Mono.just(rows));
    }

    public Mono<Row> detail(String id) {
        return find(id).map(PatrolAnomalyService::row);
    }

    Mono<PatrolExecutionEntity> find(String id) {
        return authorize(failures().toQuery().is("id", id).getParam())
                .flatMapMany(executions::query).next()
                .switchIfEmpty(Mono.error(NotFoundException::new));
    }

    @Override
    public Mono<Anomaly> authorize(String executionId, boolean transfer) {
        return Authentication.currentReactive()
                .filter(auth -> auth.hasPermission("patrol-execution", transfer ? "transferRepair" : "query"))
                .switchIfEmpty(Mono.error(AccessDenyException.NoStackTrace::new))
                .then(find(executionId))
                .flatMap(row -> PatrolProjectContext.current().flatMap(project -> {
                    project.requireProject(row.getProjectId());
                    var checked = new Anomaly(row.getProjectId(), row.getPointName());
                    return transfer
                            ? AssetsHolder.assertPermission(PatrolAssetType.patrolPlan, row.getPlanId(), CrudAssetPermission.save).thenReturn(checked)
                            : Mono.just(checked);
                }));
    }

    public Mono<Totals> totals() {
        return authorize(failures()).flatMap(query -> {
            var points = executions.getRepository().nativeQuery().setParam(query.clone())
                    .select(SelectColumn.of("pointId"))
                    .groupBy(SelectColumn.of("pointId"))
                    .fetch(ResultWrappers.map()).reactive().count();
            var pending = query.clone();
            pending.toQuery().isNull("repairOrderId");
            var transferred = query.clone();
            transferred.toQuery().notNull("repairOrderId");
            return Mono.zip(executions.count(pending), executions.count(transferred), points)
                    .map(counts -> new Totals(counts.getT1().longValue() + counts.getT2(),
                            counts.getT1(), counts.getT2(), counts.getT3()));
        });
    }

    private Mono<QueryParamEntity> authorize(QueryParamEntity query) {
        return scope.current().flatMap(current -> {
            var plans = QueryParamEntity.newQuery().is("scopeKey", current.key()).getParam();
            query.toNestQuery().and("planId", "patrol-project-patrolPlan", plans.getTerms());
            return AssetsHolder.injectQueryParam(query, PatrolAssetType.patrolPlan, "planId");
        });
    }

    private static QueryParamEntity failures() {
        var query = QueryParamEntity.newQuery().is("result", fail.name()).getParam();
        query.setPaging(false);
        return query;
    }

    private static QueryParamEntity ordered(Filter filter) {
        if (filter.from() != null && filter.to() != null && filter.to().isBefore(filter.from())) {
            throw new BusinessException("error.patrol.statistics.range");
        }
        var result = failures();
        var query = result.toQuery();
        query.orderByDesc("receiveTime").orderByAsc("id");
        if (filter.point() != null && !filter.point().isBlank()) {
            query.and("pointName", "like", "%" + filter.point().trim() + "%");
        }
        if (filter.from() != null) query.gte("belongDate", filter.from().toString());
        if (filter.to() != null) query.lte("belongDate", filter.to().toString());
        if (filter.status() == Status.pending) query.isNull("repairOrderId");
        if (filter.status() == Status.transferred) query.notNull("repairOrderId");
        return result;
    }

    public static Row row(PatrolExecutionEntity record) {
        Map<String, String> titles = record.getStandardSnapshot() == null ? Map.of() : record.getStandardSnapshot()
                .stream().filter(item -> item.title() != null)
                .collect(Collectors.toMap(PatrolStandardEntity.CheckItem::id, PatrolStandardEntity.CheckItem::title,
                        (first, second) -> first));
        List<String> items = record.getItemResults() == null ? List.of() : record.getItemResults().stream()
                .filter(item -> item.result() == fail).map(item -> titles.getOrDefault(item.itemId(), item.itemId())).toList();
        return new Row(record.getId(), record.getProjectId(), record.getProjectName(), record.getBelongDate(),
                record.getPointName(), record.getCategoryName(), record.getUserName(), record.getRoleName(),
                record.getCollectedTime() == null ? record.getReceiveTime() : record.getCollectedTime(),
                items, record.getRepairOrderNumber());
    }
}
