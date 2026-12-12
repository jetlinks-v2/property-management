package org.jetlinks.pro.property.warehouse.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.YearMonth;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class WarehouseSummary {
    private static final String MASTER = "property-warehouse-master";
    private static final String STOCK_RESOURCE = "property-warehouse-stock";
    private static final String DOCUMENT = "property-warehouse-document";
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private static final String INVENTORY = """
            with material_stock as (
                select m.id, m.safety_quantity, m.reference_price, coalesce(sum(s.quantity), 0) as quantity
                from pm_warehouse_master m
                left join pm_wh_stock s on s.material_id = m.id and s.project_id = m.project_id
                where m.project_id in (:projects) and m.kind = 'MATERIAL' and not m.deleted
                group by m.id, m.safety_quantity, m.reference_price
            )
            """;
    private static final String INVENTORY_TOTALS = """
            select count(*) as materials,
                count(*) filter (where quantity > 0) as stocked,
                count(*) filter (where quantity < safety_quantity) as alerts,
                coalesce(sum(quantity * reference_price), 0) as value
            from material_stock
            """;
    private static final String WAREHOUSES = """
            select count(*) from pm_warehouse_master
            where project_id in (:projects) and kind = 'WAREHOUSE' and not deleted
            """;
    private static final String MONTH = """
            ((d.business_date >= :firstDay and d.business_date < :nextMonth) or
             (d.business_date is null and d.created_at >= :firstTime and d.created_at < :nextTime))
            """;
    private static final String PURCHASE_VALUE = """
            select coalesce(sum(l.quantity * l.unit_price), 0)
            from pm_wh_document d
            join pm_wh_document_line l on l.document_id = d.id and l.project_id = d.project_id
            where d.project_id in (:projects) and d.kind = 'PURCHASE' and
            """ + MONTH;
    private static final String DOCUMENT_TOTALS = """
            select count(*) as total, count(*) filter (where status = 'PENDING') as pending,
                   count(*) filter (where status = 'COMPLETED') as completed
            from pm_wh_document d where d.project_id in (:projects) and kind = :kind
            """;

    private final WarehouseAccess access;
    private final DatabaseClient database;

    public Mono<Map<String, Number>> query(View view, String projectId) {
        // The common KPI action must also respect the underlying page's functional grant.
        return Authentication.currentReactive().filter(auth -> auth.hasPermission(view.resource, "query"))
                .switchIfEmpty(Mono.error(AccessDenyException.NoStackTrace::new))
                .then(Mono.defer(() -> access.projects(projectId)))
                .flatMap(projects -> {
                    if (projects.isEmpty()) {
                        return Mono.just(metrics(view, Map.of()));
                    }
                    var statement = database.sql(view.sql).bind("projects", projects);
                    if (view.monthly) {
                        var month = YearMonth.now(BUSINESS_ZONE);
                        var firstDay = month.atDay(1);
                        var nextMonth = month.plusMonths(1).atDay(1);
                        statement = statement.bind("firstDay", firstDay.toString()).bind("nextMonth", nextMonth.toString())
                                .bind("firstTime", firstDay.atStartOfDay(BUSINESS_ZONE).toInstant().toEpochMilli())
                                .bind("nextTime", nextMonth.atStartOfDay(BUSINESS_ZONE).toInstant().toEpochMilli());
                    }
                    if (view.resource.equals(DOCUMENT)) {
                        statement = statement.bind("kind", view.name());
                    }
                    return statement.fetch().one().map(row -> metrics(view, row));
                });
    }

    private static Map<String, Number> metrics(View view, Map<String, Object> row) {
        var result = new LinkedHashMap<String, Number>();
        for (var key : view.metrics) {
            result.put(key, (Number) row.getOrDefault(key, 0L));
        }
        return result;
    }

    public enum View {
        SUPPLIER(MASTER, true, """
                select count(*) as suppliers, count(*) filter (where enabled) as active,
                    (%s) as monthly_purchase,
                    (select count(*) from pm_wh_document where project_id in (:projects)
                        and kind = 'PURCHASE' and status = 'PENDING') as pending
                from pm_warehouse_master where project_id in (:projects) and kind = 'SUPPLIER' and not deleted
                """.formatted(PURCHASE_VALUE), "suppliers", "active", "monthly_purchase", "pending"),
        WAREHOUSE(MASTER, false, INVENTORY + """
                select count(*) as warehouses, coalesce(sum(area), 0) as area,
                    (select count(*) from material_stock where quantity > 0) as stocked,
                    (select count(*) from material_stock where quantity < safety_quantity) as alerts
                from pm_warehouse_master where project_id in (:projects) and kind = 'WAREHOUSE' and not deleted
                """, "warehouses", "stocked", "alerts", "area"),
        CATEGORY(MASTER, false, INVENTORY + """
                select totals.*, (select count(*) from pm_warehouse_master where project_id in (:projects)
                    and kind = 'CATEGORY' and not deleted) as categories from (%s) totals
                """.formatted(INVENTORY_TOTALS), "categories", "materials", "stocked", "value"),
        MATERIAL(MASTER, false, INVENTORY + INVENTORY_TOTALS, "materials", "stocked", "alerts", "value"),
        STOCK(STOCK_RESOURCE, false, """
                select (%s) as warehouses,
                    count(distinct s.material_id) filter (where s.quantity > 0) as stocked,
                    count(*) filter (where s.quantity > 0 and s.quantity < m.safety_quantity) as alerts,
                    coalesce(sum(s.quantity * m.reference_price), 0) as value
                from pm_wh_stock s join pm_warehouse_master m on m.id = s.material_id and m.project_id = s.project_id
                where s.project_id in (:projects) and not m.deleted
                """.formatted(WAREHOUSES), "warehouses", "stocked", "alerts", "value"),
        MOVEMENT(STOCK_RESOURCE, false, """
                select count(*) as total, count(*) filter (where quantity > 0) as inbound,
                    count(*) filter (where quantity < 0) as outbound, count(distinct warehouse_id) as warehouses
                from pm_wh_movement where project_id in (:projects)
                """, "total", "inbound", "outbound", "warehouses"),
        COUNT(DOCUMENT, false, """
                select totals.*, (select count(*) from pm_wh_document d
                    join pm_wh_document_line l on l.document_id = d.id and l.project_id = d.project_id
                    where d.project_id in (:projects) and d.kind = 'COUNT' and d.status = 'COMPLETED'
                        and l.quantity <> l.expected_quantity) as differences
                from (%s) totals
                """.formatted(DOCUMENT_TOTALS), "total", "pending", "completed", "differences"),
        TRANSFER(DOCUMENT, true, """
                select totals.*, (select count(*) from pm_wh_document d where d.project_id in (:projects)
                    and d.kind = 'TRANSFER' and d.status = 'COMPLETED' and %s) as monthly_transfers
                from (%s) totals
                """.formatted(MONTH, DOCUMENT_TOTALS), "total", "pending", "completed", "monthly_transfers"),
        PURCHASE(DOCUMENT, true, "select totals.*, (%s) as monthly_purchase from (%s) totals"
                .formatted(PURCHASE_VALUE, DOCUMENT_TOTALS), "monthly_purchase", "total", "pending", "completed"),
        RESTOCK(DOCUMENT, false, DOCUMENT_TOTALS, "total", "pending", "completed"),
        RETURN(DOCUMENT, false, DOCUMENT_TOTALS, "total", "pending", "completed");

        private final String resource;
        private final boolean monthly;
        private final String sql;
        private final String[] metrics;

        View(String resource, boolean monthly, String sql, String... metrics) {
            this.resource = resource;
            this.monthly = monthly;
            this.sql = sql;
            this.metrics = metrics;
        }
    }
}
