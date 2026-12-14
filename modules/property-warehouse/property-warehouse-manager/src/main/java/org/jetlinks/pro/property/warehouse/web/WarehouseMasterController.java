package org.jetlinks.pro.property.warehouse.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.assets.annotation.AssetsController;
import org.jetlinks.pro.property.warehouse.entity.WarehouseMasterEntity;
import org.jetlinks.pro.property.warehouse.model.WarehouseMasterRequests;
import org.jetlinks.pro.property.warehouse.service.WarehouseMasterService;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import java.util.Map;

/** 自定义分页及写入都由服务按基础目录授权后的项目范围执行。 */
@RestController
@RequestMapping("/property/warehouse")
@Resource(id = "property-warehouse-master", name = "仓储基础档案")
@Authorize
@AssetsController(ignore = true)
@Validated
@RequiredArgsConstructor
public class WarehouseMasterController {
    private final WarehouseMasterService service;

    @GetMapping("/projects/{projectId}/options")
    @ResourceAction(id = "query", name = "查询")
    public Mono<WarehouseMasterService.Options> options(@PathVariable String projectId) {
        return service.options(projectId);
    }

    @GetMapping("/masters/{kind}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<WarehouseMasterEntity>> query(@PathVariable String kind,
            @RequestParam(required = false) @Size(max = 128) String projectId,
            @RequestParam(required = false) @Size(max = 128) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") @Min(0) int pageIndex,
            @RequestParam(defaultValue = "10") @Min(1) @Max(200) int pageSize,
            @RequestParam Map<String, String> columns) {
        return service.query(kind, projectId, keyword, status, pageIndex, pageSize, columns);
    }

    @PostMapping("/masters/{kind}")
    @ResourceAction(id = "save", name = "保存")
    public Mono<WarehouseMasterEntity> create(@PathVariable String kind,
            @Valid @RequestBody WarehouseMasterRequests.Input input) {
        return service.create(kind, input);
    }

    @PutMapping("/masters/{kind}/{id}")
    @ResourceAction(id = "save", name = "保存")
    public Mono<WarehouseMasterEntity> update(@PathVariable String kind, @PathVariable String id,
            @Valid @RequestBody WarehouseMasterRequests.Input input) {
        return service.update(kind, id, input);
    }

    @DeleteMapping("/masters/{kind}/{id}")
    @ResourceAction(id = "delete", name = "删除")
    public Mono<Void> delete(@PathVariable String kind, @PathVariable String id,
            @RequestParam @Positive int version) {
        return service.delete(kind, id, version);
    }

    @PostMapping("/masters/{kind}/_import")
    @ResourceAction(id = "import", name = "导入")
    public Mono<WarehouseMasterRequests.ImportResult> importRows(@PathVariable String kind,
            @Valid @RequestBody WarehouseMasterRequests.Import input) {
        return service.importRows(kind, input);
    }
}
