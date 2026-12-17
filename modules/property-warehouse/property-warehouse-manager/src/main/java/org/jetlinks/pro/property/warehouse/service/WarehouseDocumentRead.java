package org.jetlinks.pro.property.warehouse.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.crud.query.QueryHelper;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentLineEntity;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Detail;
import org.jetlinks.pro.property.warehouse.model.WarehouseKind;
import org.jetlinks.pro.property.warehouse.model.WarehouseColumnFilters;
import org.jetlinks.pro.property.warehouse.model.WarehouseListQuery;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class WarehouseDocumentRead {
    private final WarehouseAccess access;
    private final ReactiveRepository<WarehouseDocumentEntity, String> documents;
    private final ReactiveRepository<WarehouseDocumentLineEntity, String> lines;

    public Mono<Detail> detail(String id) {
        return documents.findById(id)
                .switchIfEmpty(Mono.error(WarehouseErrors::missing))
                .flatMap(document -> access.project(document.getProjectId())
                        .then(readLines(document).collectList()).map(items -> new Detail(document, items)));
    }

    public Mono<PagerResult<Detail>> query(WarehouseKind kind, WarehouseListQuery input) {
        return query(kind, input, null, null);
    }

    Mono<PagerResult<Detail>> issues(WarehouseListQuery input, String businessType, String businessId) {
        return query(WarehouseKind.OUT, input, businessType, businessId);
    }

    private Mono<PagerResult<Detail>> query(WarehouseKind kind, WarehouseListQuery input,
                                            String businessType, String businessId) {
        return access.projects(input.projectId()).flatMap(projects -> {
            var query = input.page();
            if (projects.isEmpty()) return Mono.just(PagerResult.of(0, List.of(), query));
            query.and("projectId", "in", projects).and("kind", "eq", kind.name());
            if (businessType != null) query.and("businessType", "eq", businessType).and("businessId", "eq", businessId);
            if (present(input.status())) query.and("status", "eq", input.status());
            if (present(input.warehouseId())) query.and("warehouseId", "eq", input.warehouseId());
            WarehouseColumnFilters.contains(query, input.columns(), Set.of("number", "warehouseName", "targetWarehouseName",
                    "supplierName", "handlerName", "applicantName", "departmentName", "recipientName", "sourceDocumentNo"));
            if (input.hasKeyword()) query.toNestQuery(q -> q.and("number", "like", input.pattern())
                    .or("warehouseName", "like", input.pattern()).or("supplierName", "like", input.pattern())
                    .or("handlerName", "like", input.pattern()).or("applicantName", "like", input.pattern())
                    .or("departmentName", "like", input.pattern()).or("recipientName", "like", input.pattern())
                    .or("sourceDocumentNo", "like", input.pattern()));
            query.orderBy("createdAt").desc();
            query.orderBy("id").asc();
            return QueryHelper.queryPager(query, documents::createQuery).flatMap(page -> {
                var ids = page.getData().stream().map(WarehouseDocumentEntity::getId).toList();
                if (ids.isEmpty()) return Mono.just(PagerResult.of(page.getTotal(), List.of(), query));
                return lines.createQuery().in("projectId", projects).and("documentId", "in", ids)
                        .orderBy(org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder.asc("materialId")).fetch().collectMultimap(WarehouseDocumentLineEntity::getDocumentId)
                        .map(found -> PagerResult.of(page.getTotal(), page.getData().stream()
                                .map(row -> new Detail(row, List.copyOf(found.getOrDefault(row.getId(), List.of()))))
                                .toList(), query));
            });
        });
    }

    Mono<WarehouseDocumentEntity> lock(String id) {
        var query = new QueryParamEntity();
        query.setForUpdate(true);
        return documents.createQuery().setParam(query).where("id", id).fetchOne()
                .switchIfEmpty(Mono.error(WarehouseErrors::missing));
    }

    Flux<WarehouseDocumentLineEntity> readLines(WarehouseDocumentEntity document) {
        return lines.createQuery().where("projectId", document.getProjectId())
                .and("documentId", document.getId()).orderBy(org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder.asc("materialId")).fetch();
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
