package org.jetlinks.pro.property.warehouse.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueSource;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentLineEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseMasterEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseMovementEntity;
import org.jetlinks.pro.property.warehouse.model.WarehouseColumnFilters;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Detail;
import org.jetlinks.pro.property.warehouse.model.WarehouseListQuery;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DefaultWarehouseIssueService implements WarehouseIssueService {
    private final WarehouseAccess access;
    private final WarehouseDocuments documents;
    private final WarehouseDocumentRead read;
    private final WarehouseMasterService masters;
    private final WarehouseInventory inventory;
    private final ReactiveRepository<WarehouseMasterEntity, String> directory;
    private final ReactiveRepository<WarehouseMovementEntity, String> movements;
    private final ReactiveRepository<WarehouseDocumentEntity, String> orders;
    private final ReactiveRepository<WarehouseDocumentLineEntity, String> lines;

    @Override
    public Flux<Warehouse> listWarehouses(String projectId, String name) {
        return access.writableProject(projectId).flatMapMany(project -> {
            var query = directory.createQuery().where("projectId", project.id()).and("kind", "WAREHOUSE")
                    .and("deleted", false).and("enabled", true);
            var pattern = WarehouseColumnFilters.pattern(name);
            if (pattern != null) query.and("name", "like", pattern);
            return query.orderBy(SortOrder.asc("name")).fetch()
                    .map(w -> new Warehouse(w.getId(), w.getName(), w.getAddress(), w.getManagerName()));
        });
    }

    @Override
    public Mono<PagerResult<Material>> queryMaterials(String projectId, String warehouseId, String materialName,
                                                      String categoryId, int pageIndex, int pageSize) {
        if (invalid(warehouseId, 64)) return Mono.error(WarehouseErrors.invalid("warehouse_required"));
        var filter = new WarehouseListQuery(projectId, null, warehouseId, null, null, categoryId, null,
                pageIndex, pageSize, Map.of("materialName", Objects.toString(materialName, "")));
        return access.writableProject(projectId).then(masters.require(projectId, "WAREHOUSE", warehouseId))
                .then(inventory.queryStocks(filter, true))
                .map(page -> PagerResult.of(page.getTotal(), page.getData().stream()
                        .map(row -> new Material(row.materialId(), row.materialName(), row.categoryName(),
                                row.spec(), row.unit(), row.quantity(), row.referencePrice())).toList(), filter.page()));
    }

    @Override
    @Transactional
    public Mono<Receipt> issue(Request request) {
        if (request == null || !business(request.businessType(), request.businessId())
                || (request.businessNo() != null && !request.businessNo().isBlank() && invalid(request.businessNo(), 128))) {
            return Mono.error(WarehouseErrors.invalid("issue_source"));
        }
        if (request.clientRequestId() == null || invalid(request.projectId(), 64)
                || invalid(request.warehouseId(), 64) || request.remark() != null && request.remark().length() > 500) {
            return Mono.error(WarehouseErrors.invalid("invalid_request"));
        }
        if (request.lines() == null || request.lines().isEmpty() || request.lines().size() > 200
                || request.lines().stream().anyMatch(line -> line == null || invalid(line.materialId(), 64))) {
            return Mono.error(WarehouseErrors.invalid("invalid_lines"));
        }
        return documents.issue(request).flatMap(detail -> receipts(request.projectId(), List.of(detail))
                .map(rows -> rows.get(0)));
    }

    @Override
    public Mono<PagerResult<Receipt>> queryIssues(String projectId, WarehouseIssueSource businessType,
                                                  String businessId, int pageIndex, int pageSize) {
        if (!business(businessType, businessId)) return Mono.error(WarehouseErrors.invalid("issue_source"));
        var input = new WarehouseListQuery(projectId, null, null, null, "COMPLETED", null, null, pageIndex, pageSize);
        return access.project(projectId).then(read.issues(input, businessType.name(), businessId))
                .flatMap(page -> receipts(projectId, page.getData())
                        .map(rows -> PagerResult.of(page.getTotal(), rows, input.page())));
    }

    private static boolean business(WarehouseIssueSource type, String id) {
        return type != null && type != WarehouseIssueSource.MANUAL && !invalid(id, 64);
    }

    private static boolean invalid(String value, int max) {
        return value == null || value.isBlank() || value.length() > max || !value.equals(value.trim());
    }

    private record Key(String documentId, String materialId) {}

    private Mono<List<Receipt>> receipts(String projectId, List<Detail> page) {
        if (page.isEmpty()) return Mono.just(List.of());
        var ids = page.stream().map(detail -> detail.document().getId()).toList();
        return movements.createQuery().where("projectId", projectId).in("documentId", ids).fetch()
                .collectMap(row -> new Key(row.getDocumentId(), row.getMaterialId()), WarehouseMovementEntity::getAfterQuantity)
                .flatMap(balances -> returns(projectId, ids).map(returned -> page.stream()
                        .map(detail -> receipt(detail, balances, returned)).toList()));
    }

    private Mono<Map<Key, BigDecimal>> returns(String projectId, List<String> ids) {
        return orders.createQuery().where("projectId", projectId).and("kind", "RESTOCK").and("status", "COMPLETED")
                .in("sourceDocumentId", ids).fetch()
                .collectMap(WarehouseDocumentEntity::getId, WarehouseDocumentEntity::getSourceDocumentId)
                .flatMap(sources -> {
                    if (sources.isEmpty()) return Mono.just(Map.of());
                    return lines.createQuery().where("projectId", projectId).in("documentId", sources.keySet()).fetch()
                            .collect(Collectors.toMap(row -> new Key(sources.get(row.getDocumentId()), row.getMaterialId()),
                                    WarehouseDocumentLineEntity::getQuantity, BigDecimal::add));
                });
    }

    private static Receipt receipt(Detail detail, Map<Key, BigDecimal> balances, Map<Key, BigDecimal> returns) {
        var doc = detail.document();
        var items = detail.lines().stream().map(line -> {
            var key = new Key(doc.getId(), line.getMaterialId());
            var returned = returns.getOrDefault(key, BigDecimal.ZERO);
            var net = line.getQuantity().subtract(returned);
            var price = Objects.requireNonNullElse(line.getUnitPrice(), BigDecimal.ZERO);
            return new Item(line.getMaterialId(), line.getMaterialName(), line.getSpec(), line.getUnit(),
                    line.getQuantity(), price, price.multiply(line.getQuantity()), balances.get(key),
                    returned, net, price.multiply(net));
        }).toList();
        return new Receipt(doc.getId(), doc.getNumber(), WarehouseIssueSource.valueOf(doc.getBusinessType()),
                doc.getBusinessId(), doc.getBusinessNo(), doc.getWarehouseId(), doc.getWarehouseName(),
                doc.getRecipientName(), doc.getHandlerName(), doc.getStatus(), doc.getCompletedAt(), doc.getRemark(),
                items.stream().map(Item::amount).reduce(BigDecimal.ZERO, BigDecimal::add),
                items.stream().map(Item::netAmount).reduce(BigDecimal.ZERO, BigDecimal::add), items);
    }
}
