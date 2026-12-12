package org.jetlinks.pro.property.warehouse.service;

import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.jetlinks.pro.property.warehouse.service.WarehouseSummary.View.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = WarehouseMasterPersistenceTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class WarehouseSummaryPersistenceTest {
    private static final String MASTER = "property-warehouse-master";
    private static final String INVENTORY = "property-warehouse-stock";
    private static final String DOCUMENT = "property-warehouse-document";
    private static final Duration WAIT = Duration.ofSeconds(20);

    @Autowired DatabaseClient database;
    @Autowired WarehouseSummary summary;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WarehouseMasterPersistenceTest.database(registry);
    }

    @Test
    void aggregatesWholeVisibleProjectsAndPreservesBusinessDateAndInventoryUnits() {
        seed();
        var access = access(List.of("summary-a"), MASTER, INVENTORY, DOCUMENT);
        assertMetrics(SUPPLIER, null, access, Map.of("suppliers", 1, "active", 1, "monthly_purchase", 15, "pending", 1));
        assertMetrics(WAREHOUSE, null, access, Map.of("warehouses", 2, "stocked", 1, "alerts", 1, "area", 200));
        assertMetrics(CATEGORY, null, access, Map.of("categories", 1, "materials", 2, "stocked", 1, "value", 18));
        assertMetrics(MATERIAL, null, access, Map.of("materials", 2, "stocked", 1, "alerts", 1, "value", 18));
        assertMetrics(STOCK, null, access, Map.of("warehouses", 2, "stocked", 1, "alerts", 1, "value", 18));
        assertMetrics(MOVEMENT, null, access, Map.of("total", 2, "inbound", 1, "outbound", 1, "warehouses", 2));
        assertMetrics(COUNT, null, access, Map.of("total", 1, "pending", 0, "completed", 1, "differences", 1));
        assertMetrics(TRANSFER, null, access, Map.of("total", 1, "pending", 0, "completed", 1, "monthly_transfers", 1));
        assertMetrics(PURCHASE, null, access, Map.of("monthly_purchase", 15, "total", 2, "pending", 1, "completed", 1));
        assertMetrics(RESTOCK, null, access, Map.of("total", 0, "pending", 0, "completed", 0));
        assertMetrics(RETURN, null, access, Map.of("total", 0, "pending", 0, "completed", 0));

        var bothProjects = access(List.of("summary-a", "summary-b"), MASTER);
        assertMetrics(SUPPLIER, null, bothProjects, Map.of("suppliers", 2, "active", 2, "monthly_purchase", 15, "pending", 1));
        assertMetrics(SUPPLIER, "summary-b", bothProjects, Map.of("suppliers", 1, "active", 1, "monthly_purchase", 0, "pending", 0));
    }

    @Test
    void requiresThePageGrantAndRejectsUnauthorizedProjects() {
        var access = access(List.of("summary-a"), MASTER);
        StepVerifier.create(summary.query(PURCHASE, "summary-a").contextWrite(access))
                .expectError(AccessDenyException.class).verify(WAIT);
        StepVerifier.create(summary.query(SUPPLIER, "summary-b").contextWrite(access))
                .expectError(AccessDenyException.class).verify(WAIT);
        assertMetrics(SUPPLIER, null, access(List.of(), MASTER),
                Map.of("suppliers", 0, "active", 0, "monthly_purchase", 0, "pending", 0));
    }

    private void assertMetrics(WarehouseSummary.View view, String project, Context access, Map<String, Integer> expected) {
        var result = summary.query(view, project).contextWrite(access).block(WAIT);
        assertEquals(expected.keySet(), result.keySet());
        expected.forEach((key, value) -> assertEquals(0,
                new BigDecimal(result.get(key).toString()).compareTo(BigDecimal.valueOf(value)), view + " " + key));
    }

    private void seed() {
        database.sql("""
                insert into pm_warehouse_master
                    (id, project_id, kind, code, name, enabled, deleted, active_key, version, area, safety_quantity, reference_price)
                values
                    ('sup-a', 'summary-a', 'SUPPLIER', 'S', 'S', true, false, 'active', 1, null, null, null),
                    ('sup-b', 'summary-b', 'SUPPLIER', 'S', 'S', true, false, 'active', 1, null, null, null),
                    ('del-a', 'summary-a', 'SUPPLIER', 'D', 'D', false, true, 'del-a', 2, null, null, null),
                    ('wh-a', 'summary-a', 'WAREHOUSE', 'A', 'A', true, false, 'active', 1, 70, null, null),
                    ('wh-b', 'summary-a', 'WAREHOUSE', 'B', 'B', true, false, 'active', 1, 130, null, null),
                    ('cat-a', 'summary-a', 'CATEGORY', 'A', 'A', true, false, 'active', 1, null, null, null),
                    ('mat-a', 'summary-a', 'MATERIAL', 'A', 'A', true, false, 'active', 1, null, 3, 3),
                    ('mat-b', 'summary-a', 'MATERIAL', 'B', 'B', true, false, 'active', 1, null, 2, 4)
                """).fetch().rowsUpdated().block(WAIT);
        database.sql("""
                insert into pm_wh_stock (id, project_id, warehouse_id, material_id, quantity, updated_at) values
                    ('stk-a', 'summary-a', 'wh-a', 'mat-a', 2, 1), ('stk-b', 'summary-a', 'wh-b', 'mat-a', 4, 1)
                """).fetch().rowsUpdated().block(WAIT);
        var month = YearMonth.now(ZoneId.of("Asia/Shanghai"));
        database.sql("""
                insert into pm_wh_document (id, project_id, number, kind, status, creator_id, created_at, business_date, version)
                values ('pur-a', 'summary-a', 'PA', 'PURCHASE', 'PENDING', 'creator', 1, :currentDate, 0),
                    ('pur-b', 'summary-a', 'PB', 'PURCHASE', 'COMPLETED', 'creator', :currentTime, :previousDate, 1),
                    ('count-a', 'summary-a', 'CA', 'COUNT', 'COMPLETED', 'creator', 1, :currentDate, 1),
                    ('tx-a', 'summary-a', 'TA', 'TRANSFER', 'COMPLETED', 'creator', :currentTime, null, 1)
                """).bind("currentDate", month.atDay(1).toString())
                .bind("currentTime", month.atDay(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli())
                .bind("previousDate", month.minusMonths(1).atDay(1).toString()).fetch().rowsUpdated().block(WAIT);
        database.sql("""
                insert into pm_wh_document_line
                    (id, project_id, document_id, material_id, material_code, material_name, quantity, unit_price, expected_quantity)
                values ('pur-al', 'summary-a', 'pur-a', 'mat-a', 'A', 'A', 5, 3, null),
                    ('pur-bl', 'summary-a', 'pur-b', 'mat-a', 'A', 'A', 2, 100, null),
                    ('count-l', 'summary-a', 'count-a', 'mat-a', 'A', 'A', 4, null, 3)
                """).fetch().rowsUpdated().block(WAIT);
        database.sql("""
                insert into pm_wh_movement (id, project_id, warehouse_id, warehouse_name, material_id, material_name,
                    document_id, document_no, kind, before_quantity, quantity, after_quantity, created_at)
                values ('move-a', 'summary-a', 'wh-a', 'A', 'mat-a', 'A', 'count-a', 'CA', 'COUNT', 1, 1, 2, 1),
                    ('move-b', 'summary-a', 'wh-b', 'B', 'mat-a', 'A', 'tx-a', 'TA', 'TRANSFER', 5, -1, 4, 1)
                """).fetch().rowsUpdated().block(WAIT);
    }

    private static Context access(List<String> projects, String... resources) {
        var authentication = mock(Authentication.class);
        for (String resource : resources) {
            when(authentication.hasPermission(resource, "query")).thenReturn(true);
        }
        return Context.of(Authentication.class, authentication, "projects", projects);
    }
}
