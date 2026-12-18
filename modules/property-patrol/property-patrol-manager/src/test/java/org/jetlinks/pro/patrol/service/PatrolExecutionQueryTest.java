package org.jetlinks.pro.patrol.service;

import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.patrol.asset.PatrolAssetType;
import org.jetlinks.pro.patrol.entity.PatrolExecutionEntity;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 计数省去快照关联后仍保留页数据、嵌套筛选和计划资产边界。 */
class PatrolExecutionQueryTest {
    @Test
    void anomalyCountsAndFiltersUseAuthorizedFailedExecutionsAndHistoricalItemTitles() {
        var f = new PatrolWorkflowTest();
        f.setup();
        try {
            f.db.enableTenantQueries();
            f.seedTask(2);
            f.seedPlan("hidden-plan", "south");
            fact(f, "normal", "task", "plan");
            var failed = PatrolExecutionEntity.CheckResult.fail;
            var snapshot = new org.jetlinks.pro.patrol.entity.PatrolStandardEntity.CheckItem(
                    "lock", "门锁状态", true, List.of("正常", "损坏"));
            for (String id : List.of("pending", "transferred", "hidden")) {
                var row = newFact(id, "task", "hidden".equals(id) ? "hidden-plan" : "plan");
                row.setResult(failed);
                row.setStandardSnapshot(List.of(snapshot));
                row.setItemResults(List.of(new PatrolExecutionEntity.ItemResult("lock", failed)));
                row.setPointName("东门");
                row.setBelongDate("2026-12-16");
                if ("transferred".equals(id)) {
                    row.setRepairOrderId("repair-1");
                    row.setRepairOrderNumber("BS-001");
                }
                f.executions.insert(row).block();
            }

            var scope = mock(org.jetlinks.pro.patrol.integration.PatrolScope.class);
            when(scope.current()).thenReturn(Mono.just(new org.jetlinks.pro.patrol.integration.PatrolScope.Current("app")));
            var anomalies = new PatrolAnomalyService(f.executions, scope);
            var day = LocalDate.of(2026, 12, 16);
            var page = anomalies.page(new PatrolAnomalyService.Filter("东", day, day, PatrolAnomalyService.Status.pending),
                    0, 20).contextWrite(f.identity).block();
            assertEquals(1, page.getTotal());
            assertEquals("pending", page.getData().get(0).id());
            assertEquals(List.of("pending"), anomalies.exportRows(new PatrolAnomalyService.Filter(
                    "东", day, day, PatrolAnomalyService.Status.pending)).contextWrite(f.identity).block().stream()
                    .map(PatrolAnomalyService.Row::id).toList());
            assertEquals(List.of("门锁状态"), page.getData().get(0).items());
            assertEquals(new PatrolAnomalyService.Totals(2, 1, 1, 1), anomalies.totals().contextWrite(f.identity).block());
            assertEquals("BS-001", anomalies.detail("transferred").contextWrite(f.identity).block().repairOrderNumber());
            StepVerifier.create(anomalies.detail("hidden").contextWrite(f.identity))
                    .expectError(org.hswebframework.web.exception.NotFoundException.class).verify();
        } finally {
            f.close();
        }
    }

    @Test
    void storedAndSnapshotFiltersKeepTheSameAuthorizedCountAndPage() {
        var f = new PatrolWorkflowTest();
        f.setup();
        try {
            f.db.enableTenantQueries();
            var first = f.seedTask(2);
            var second = f.tasks.findById(first.getId()).block();
            second.setId("second"); second.setPeriodNo(2); second.setStartTime(first.getStartTime() + 1);
            second.setCategoryId("second-category"); second.setCategoryName("Second");
            f.tasks.insert(second).block();
            fact(f, "one", "task", "plan");
            fact(f, "two", "second", "plan");
            f.seedPlan("hidden-plan", "south");
            fact(f, "hidden", "second", "hidden-plan");

            var stored = QueryParamEntity.newQuery().is("userId", "alice").getParam();
            stored.setPageSize(1);
            var page = authorized(stored).flatMap(f.executions::queryPager).contextWrite(f.identity).block();
            assertEquals(2, page.getTotal()); assertEquals(1, page.getData().size());
            assertNotNull(page.getData().get(0).getPeriodStartTime());
            assertEquals(2, authorized(stored).flatMap(f.executions::count).contextWrite(f.identity).block());

            var category = QueryParamEntity.newQuery().is("categoryId", "second-category").getParam();
            var filtered = authorized(category).flatMap(f.executions::queryPager).contextWrite(f.identity).block();
            assertEquals(1, filtered.getTotal()); assertEquals("two", filtered.getData().get(0).getId());
            var nested = QueryParamEntity.newQuery().nest(q -> q.is("categoryId", "second-category")
                    .or("userId", "nobody")).getParam();
            assertEquals(1, authorized(nested).flatMap(f.executions::count).contextWrite(f.identity).block());
            var period = QueryParamEntity.newQuery().gt("startTime", first.getStartTime()).getParam();
            assertEquals(1, authorized(period).flatMap(f.executions::count).contextWrite(f.identity).block());
            var role = QueryParamEntity.newQuery().is("roleId", "post").getParam();
            assertEquals(2, authorized(role).flatMap(f.executions::count).contextWrite(f.identity).block());
            var empty = QueryParamEntity.newQuery().is("userId", "nobody").getParam();
            assertEquals(0, authorized(empty).flatMap(f.executions::queryPager).contextWrite(f.identity).block().getTotal());
        } finally {
            f.close();
        }
    }

    private Mono<QueryParamEntity> authorized(QueryParamEntity query) {
        return AssetsHolder.injectQueryParam(query, PatrolAssetType.patrolPlan, "planId");
    }

    private void fact(PatrolWorkflowTest f, String id, String task, String plan) {
        f.executions.insert(newFact(id, task, plan)).block();
    }

    private PatrolExecutionEntity newFact(String id, String task, String plan) {
        var fact = new PatrolExecutionEntity();
        fact.setId(id); fact.setTaskId(task); fact.setPlanId(plan); fact.setPointId("point");
        fact.setUserId("alice"); fact.setUserName("Alice"); fact.setRequestId(id);
        fact.setReceiveTime(System.currentTimeMillis());
        return fact;
    }
}
