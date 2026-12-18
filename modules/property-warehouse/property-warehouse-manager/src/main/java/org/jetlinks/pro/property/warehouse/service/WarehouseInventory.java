package org.jetlinks.pro.property.warehouse.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.crud.query.QueryHelper;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentLineEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseMasterEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseMovementEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseStockEntity;
import org.jetlinks.pro.property.warehouse.model.WarehouseListQuery;
import org.jetlinks.pro.property.warehouse.model.WarehouseColumnFilters;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class WarehouseInventory {
    private final ReactiveRepository<WarehouseStockEntity, String> stocks;
    private final ReactiveRepository<WarehouseMovementEntity, String> movements;
    private final ReactiveRepository<WarehouseMasterEntity, String> masters;
    private final WarehouseAccess access;

    public Mono<PagerResult<StockRow>> queryStocks(WarehouseListQuery input) {
        return queryStocks(input, false);
    }

    Mono<PagerResult<StockRow>> queryStocks(WarehouseListQuery input, boolean issueOnly) {
        return access.projects(input.projectId()).flatMap(ids -> {
            if (ids.isEmpty()) return Mono.just(PagerResult.of(0, List.of(), input.page()));
            var query = input.page();
            query.and("projectId", "in", ids);
            if (present(input.warehouseId())) query.and("warehouseId", "eq", input.warehouseId());
            if (present(input.materialId())) query.and("materialId", "eq", input.materialId());
            query.orderBy("updatedAt").desc();
            query.orderBy("id").asc();
            if (present(input.status())) query.and("id", StockStatusTerm.TYPE, input.status());
            var lookup = new StockLookupTerm.Filter(input.keyword(), input.categoryId(),
                    input.columns().get("warehouseName"), input.columns().get("materialName"), input.columns().get("spec"), issueOnly);
            if (lookup.active()) {
                query.and("id", StockLookupTerm.TYPE,
                        lookup);
            }
            return stockPage(input, query);
        });
    }

    private Mono<PagerResult<StockRow>> stockPage(WarehouseListQuery input,
                                                  org.hswebframework.web.api.crud.entity.QueryParamEntity query) {
        return QueryHelper.queryPager(query, stocks::createQuery).flatMap(page -> {
            var ids = new HashSet<String>();
            for (var stock : page.getData()) {
                ids.add(stock.getWarehouseId());
                ids.add(stock.getMaterialId());
            }
            if (ids.isEmpty()) return Mono.just(PagerResult.of(page.getTotal(), List.of(), input.page()));
            return masters.createQuery().in("id", ids).fetch().collectMap(WarehouseMasterEntity::getId)
                    .flatMap(found -> {
                        var categories = found.values().stream().map(WarehouseMasterEntity::getCategoryId)
                                .filter(WarehouseInventory::present).distinct().toList();
                        var categoryRows = categories.isEmpty() ? Mono.just(Map.<String, WarehouseMasterEntity>of())
                                : masters.createQuery().in("id", categories).fetch()
                                        .collectMap(WarehouseMasterEntity::getId);
                        return categoryRows.map(byId -> PagerResult.of(page.getTotal(), page.getData().stream()
                                .map(row -> StockRow.of(row, found, byId)).toList(), input.page()));
                    });
        });
    }

    public Mono<PagerResult<WarehouseMovementEntity>> queryMovements(WarehouseListQuery input) {
        return access.projects(input.projectId()).flatMap(ids -> {
            if (ids.isEmpty()) return Mono.just(PagerResult.of(0, List.of(), input.page()));
            var query = input.page();
            query.and("projectId", "in", ids);
            query.orderBy("createdAt").desc();
            query.orderBy("id").asc();
            if (present(input.warehouseId())) query.and("warehouseId", "eq", input.warehouseId());
            if (present(input.materialId())) query.and("materialId", "eq", input.materialId());
            if (present(input.status())) query.and("kind", "eq", input.status());
            if ("IN".equals(input.direction())) query.and("quantity", "gt", BigDecimal.ZERO);
            if ("OUT".equals(input.direction())) query.and("quantity", "lt", BigDecimal.ZERO);
            WarehouseColumnFilters.contains(query, input.columns(), Set.of("warehouseName", "materialName", "documentNo",
                    "handlerName", "operatorName", "businessNo"));
            var source = input.columns().get("businessType");
            if (present(source)) query.and("businessType", "eq", source);
            if (input.hasKeyword()) query.toNestQuery(q -> q.and("materialName", "like", input.pattern())
                    .or("documentNo", "like", input.pattern()).or("departmentName", "like", input.pattern())
                    .or("recipientName", "like", input.pattern()).or("handlerName", "like", input.pattern()));
            return QueryHelper.queryPager(query, movements::createQuery);
        });
    }

    Mono<BigDecimal> quantity(String projectId, String warehouseId, String materialId) {
        return balance(projectId, warehouseId, materialId).map(WarehouseStockEntity::getQuantity)
                .defaultIfEmpty(BigDecimal.ZERO);
    }

    Flux<WarehouseStockEntity> warehouseStocks(String projectId, String warehouseId) {
        return stocks.createQuery().where("projectId", projectId)
                .and("warehouseId", warehouseId).orderBy(org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder.asc("materialId")).fetch();
    }

    private Mono<WarehouseStockEntity> balance(String projectId, String warehouseId, String materialId) {
        return stocks.createQuery().where("projectId", projectId)
                .and("warehouseId", warehouseId).and("materialId", materialId).fetchOne();
    }

    /** Called inside the document transaction while its warehouse master rows are locked. */
    Mono<Void> post(WarehouseDocumentEntity document, WarehouseDocumentLineEntity line,
                    String warehouseId, String warehouseName, Function<BigDecimal, BigDecimal> change) {
        return balance(document.getProjectId(), warehouseId, line.getMaterialId())
                .defaultIfEmpty(new WarehouseStockEntity())
                .flatMap(stock -> {
                    boolean isNew = stock.getId() == null;
                    BigDecimal before = isNew ? BigDecimal.ZERO : stock.getQuantity();
                    BigDecimal delta = change.apply(before);
                    if (document.getBusinessId() != null && before.add(delta).signum() < 0) {
                        var key = "error.property_warehouse_issue_shortage";
                        throw new BusinessException.NoStackTrace(
                                key, key, 409, line.getMaterialName(), line.getQuantity(), before);
                    }
                    BigDecimal after = WarehouseRules.balance(before, delta);
                    if (delta.signum() == 0) return Mono.empty();
                    stock.setProjectId(document.getProjectId());
                    stock.setWarehouseId(warehouseId);
                    stock.setMaterialId(line.getMaterialId());
                    stock.setQuantity(after);
                    stock.setUpdatedAt(document.getCompletedAt());
                    if (isNew) stock.setId(UUID.randomUUID().toString());
                    var movement = movement(document, line, warehouseId, warehouseName, before, delta, after);
                    return (isNew ? stocks.insert(stock) : stocks.updateById(stock.getId(), stock))
                            .then(movements.insert(movement)).then();
                });
    }

    private WarehouseMovementEntity movement(WarehouseDocumentEntity doc, WarehouseDocumentLineEntity line,
            String warehouseId, String warehouseName, BigDecimal before, BigDecimal delta, BigDecimal after) {
        var flow = new WarehouseMovementEntity();
        flow.setId(UUID.randomUUID().toString());
        flow.setProjectId(doc.getProjectId());
        flow.setWarehouseId(warehouseId);
        flow.setWarehouseName(warehouseName);
        flow.setMaterialId(line.getMaterialId());
        flow.setMaterialName(line.getMaterialName());
        flow.setUnit(line.getUnit());
        flow.setDocumentId(doc.getId());
        flow.setDocumentNo(doc.getNumber());
        flow.setKind(doc.getKind());
        flow.setBusinessType(doc.getBusinessType());
        flow.setBusinessId(doc.getBusinessId());
        flow.setBusinessNo(doc.getBusinessNo());
        flow.setBeforeQuantity(before);
        flow.setQuantity(delta);
        flow.setAfterQuantity(after);
        flow.setHandlerName(doc.getHandlerName());
        flow.setDepartmentName(doc.getDepartmentName());
        flow.setRecipientName(doc.getRecipientName());
        flow.setApplicantName(doc.getApplicantName());
        flow.setBusinessDate(doc.getBusinessDate());
        flow.setOperatorName(doc.getOperatorName());
        flow.setCreatedAt(doc.getCompletedAt());
        return flow;
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    public record StockRow(String id, String projectId, String warehouseId, String warehouseName,
                           String materialId, String materialCode, String materialName, String categoryName,
                           String unit, String spec, BigDecimal quantity, BigDecimal safetyQuantity,
                           BigDecimal referencePrice) {
        static StockRow of(WarehouseStockEntity stock, Map<String, WarehouseMasterEntity> found,
                           Map<String, WarehouseMasterEntity> categories) {
            var warehouse = found.get(stock.getWarehouseId());
            var material = found.get(stock.getMaterialId());
            if (warehouse == null || material == null) throw WarehouseErrors.conflict("missing_reference");
            var category = material.getCategoryId() == null ? null : categories.get(material.getCategoryId());
            return new StockRow(stock.getId(), stock.getProjectId(), warehouse.getId(), warehouse.getName(),
                    material.getId(), material.getCode(), material.getName(), category == null ? null : category.getName(),
                    material.getUnit(), material.getSpec(), stock.getQuantity(),
                    material.getSafetyQuantity(), material.getReferencePrice());
        }
    }
}
