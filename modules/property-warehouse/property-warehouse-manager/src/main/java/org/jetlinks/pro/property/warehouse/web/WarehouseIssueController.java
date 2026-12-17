package org.jetlinks.pro.property.warehouse.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService.Line;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService.Material;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService.Receipt;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService.Request;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService.Warehouse;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueSource;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/property/warehouse/issue")
@Resource(id = "property-warehouse-document", name = "仓库单据")
@Authorize
@RequiredArgsConstructor
public class WarehouseIssueController {
    private final WarehouseIssueService issues;

    @GetMapping("/warehouses")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<Warehouse>> warehouses(@RequestParam String projectId,
                                           @RequestParam(required = false) String name) {
        return issues.listWarehouses(projectId, name).collectList();
    }

    @GetMapping("/materials")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<Material>> materials(@RequestParam String projectId, @RequestParam String warehouseId,
            @RequestParam(required = false) String materialName, @RequestParam(required = false) String categoryId,
            @RequestParam(defaultValue = "0") int pageIndex, @RequestParam(defaultValue = "20") int pageSize) {
        return issues.queryMaterials(projectId, warehouseId, materialName, categoryId, pageIndex, pageSize);
    }

    public record IssueInput(@NotBlank String projectId, @NotBlank String warehouseId,
                             @NotNull WarehouseIssueSource businessType, @NotBlank String businessId,
                             String businessNo, @NotNull UUID clientRequestId,
                             String remark, @NotNull List<Line> lines) {}

    @PostMapping
    @ResourceAction(id = "save", name = "新增")
    public Mono<Receipt> issue(@Valid @RequestBody IssueInput input) {
        return issues.issue(new Request(input.projectId(), input.warehouseId(), input.businessType(), input.businessId(),
                input.businessNo(), input.clientRequestId(), input.remark(), input.lines()));
    }

    @GetMapping("/records")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<Receipt>> records(@RequestParam String projectId, @RequestParam String businessId,
            @RequestParam WarehouseIssueSource businessType,
            @RequestParam(defaultValue = "0") int pageIndex, @RequestParam(defaultValue = "20") int pageSize) {
        return issues.queryIssues(projectId, businessType, businessId, pageIndex, pageSize);
    }
}
