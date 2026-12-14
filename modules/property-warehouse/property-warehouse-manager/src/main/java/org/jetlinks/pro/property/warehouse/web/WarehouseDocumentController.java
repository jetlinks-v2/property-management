package org.jetlinks.pro.property.warehouse.web;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Complete;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Create;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Detail;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Reject;
import org.jetlinks.pro.property.warehouse.model.WarehouseKind;
import org.jetlinks.pro.property.warehouse.model.WarehouseListQuery;
import org.jetlinks.pro.property.warehouse.service.WarehouseDocumentRead;
import org.jetlinks.pro.property.warehouse.service.WarehouseDocuments;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import java.util.Map;

@RestController
@RequestMapping("/property/warehouse/documents")
@Resource(id = "property-warehouse-document", name = "仓库单据")
@Authorize
@RequiredArgsConstructor
public class WarehouseDocumentController {
    private final WarehouseDocumentRead read;
    private final WarehouseDocuments documents;

    @GetMapping("/{kind}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<Detail>> query(@PathVariable WarehouseKind kind,
            @RequestParam(required = false) String projectId, @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String warehouseId, @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int pageIndex, @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam Map<String, String> columns) {
        return read.query(kind, new WarehouseListQuery(projectId, keyword, warehouseId, null, status, null, null, pageIndex, pageSize, columns));
    }

    @GetMapping("/detail/{id}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<Detail> detail(@PathVariable String id) {
        return read.detail(id);
    }

    @PostMapping("/{kind}")
    @ResourceAction(id = "save", name = "新增")
    public Mono<Detail> create(@PathVariable WarehouseKind kind, @Valid @RequestBody Create input) {
        return documents.create(kind, input);
    }

    @PostMapping("/detail/{id}/_complete")
    @ResourceAction(id = "complete", name = "办理")
    public Mono<Detail> complete(@PathVariable String id, @Valid @RequestBody Complete input) {
        return documents.complete(id, input);
    }

    @PostMapping("/detail/{id}/_reject")
    @ResourceAction(id = "reject", name = "驳回")
    public Mono<Detail> reject(@PathVariable String id, @Valid @RequestBody Reject input) {
        return documents.reject(id, input);
    }
}
