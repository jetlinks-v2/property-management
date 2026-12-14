package org.jetlinks.pro.property.warehouse.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentLineEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseMasterEntity;
import org.jetlinks.pro.property.warehouse.model.WarehouseKind;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

@Service
@RequiredArgsConstructor
class WarehouseDocumentReferences {
    private final WarehouseMasterService masters;
    private final WarehouseDocumentRead read;
    private final ReactiveRepository<WarehouseDocumentEntity, String> documents;
    private final ReactiveRepository<WarehouseDocumentLineEntity, String> lines;

    Mono<Map<String, WarehouseMasterEntity>> reserve(WarehouseDocumentEntity document, List<String> materials) {
        // A stable order lets concurrent transfers lock the same two warehouses without opposing lock order.
        var references = new TreeMap<String, String>();
        putReference(references, document.getWarehouseId(), "WAREHOUSE");
        putReference(references, document.getTargetWarehouseId(), "WAREHOUSE");
        putReference(references, document.getSupplierId(), "SUPPLIER");
        for (String id : materials) putReference(references, id, "MATERIAL");
        return Flux.fromIterable(references.entrySet())
                .concatMap(entry -> masters.reserve(document.getProjectId(), entry.getValue(), entry.getKey()))
                .collectMap(WarehouseMasterEntity::getId);
    }

    private void putReference(Map<String, String> references, String id, String type) {
        if (id == null) return;
        String existing = references.putIfAbsent(id, type);
        if (existing != null && !type.equals(existing)) throw WarehouseErrors.invalid("wrong_reference");
    }

    Mono<Void> checkSource(WarehouseDocumentEntity document, List<WarehouseDocumentLineEntity> items) {
        if (document.getSourceDocumentId() == null) return Mono.empty();
        var expected = WarehouseKind.RESTOCK.name().equals(document.getKind()) ? WarehouseKind.OUT : WarehouseKind.PURCHASE;
        // Lock the source until the return commits; two pending returns may share a source.
        return read.lock(document.getSourceDocumentId()).flatMap(source -> {
            if (!Objects.equals(source.getProjectId(), document.getProjectId())
                    || !source.getKind().equals(expected.name()) || !"COMPLETED".equals(source.getStatus())
                    || expected == WarehouseKind.PURCHASE && !Objects.equals(source.getSupplierId(), document.getSupplierId())) {
                return Mono.error(WarehouseErrors.invalid("invalid_source"));
            }
            if (expected == WarehouseKind.OUT && !Objects.equals(source.getWarehouseId(), document.getWarehouseId())) {
                return Mono.error(WarehouseErrors.invalid("restock_warehouse_mismatch"));
            }
            document.setSourceDocumentNo(source.getNumber());
            if (expected == WarehouseKind.OUT) {
                document.setDepartmentId(source.getDepartmentId());
                document.setDepartmentName(source.getDepartmentName());
            }
            return read.readLines(source).collectMap(WarehouseDocumentLineEntity::getMaterialId)
                    .flatMap(original -> returns(document).doOnNext(returned -> {
                        for (var line : items) {
                            var sourceLine = original.get(line.getMaterialId());
                            if (sourceLine == null) throw WarehouseErrors.invalid("invalid_source");
                            WarehouseRules.checkReturn(sourceLine.getQuantity(),
                                    returned.getOrDefault(line.getMaterialId(), BigDecimal.ZERO), line.getQuantity());
                        }
                    })).then();
        });
    }

    private Mono<Map<String, BigDecimal>> returns(WarehouseDocumentEntity document) {
        return documents.createQuery().where("projectId", document.getProjectId())
                .and("sourceDocumentId", document.getSourceDocumentId()).and("kind", document.getKind())
                .and("status", "COMPLETED").fetch().map(WarehouseDocumentEntity::getId).collectList()
                .flatMap(ids -> {
                    if (ids.isEmpty()) return Mono.just(Map.of());
                    return lines.createQuery().where("projectId", document.getProjectId()).in("documentId", ids)
                            .fetch().collect(() -> new java.util.HashMap<String, BigDecimal>(),
                                    (result, line) -> result.merge(line.getMaterialId(), line.getQuantity(), BigDecimal::add))
                            .map(Map::copyOf);
                });
    }
}
