package org.jetlinks.pro.property.warehouse.web;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.warehouse.entity.WarehouseMovementEntity;
import org.jetlinks.pro.property.warehouse.model.WarehouseListQuery;
import org.jetlinks.pro.property.warehouse.service.WarehouseInventory;
import org.jetlinks.pro.property.warehouse.service.WarehouseInventory.StockRow;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import java.util.Map;

@RestController
@RequestMapping("/property/warehouse")
@Resource(id = "property-warehouse-stock", name = "仓库库存和流水")
@Authorize
@RequiredArgsConstructor
public class WarehouseStockController {
    private final WarehouseInventory inventory;

    @GetMapping("/stocks")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<StockRow>> stocks(
            @RequestParam(required = false) String projectId, @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String warehouseId, @RequestParam(required = false) String materialId,
            @RequestParam(required = false) String categoryId, @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int pageIndex, @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam Map<String, String> columns) {
        return inventory.queryStocks(new WarehouseListQuery(projectId, keyword, warehouseId, materialId, status, categoryId, null, pageIndex, pageSize, columns));
    }

    @GetMapping("/movements")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<WarehouseMovementEntity>> movements(
            @RequestParam(required = false) String projectId, @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String warehouseId, @RequestParam(required = false) String materialId,
            @RequestParam(required = false) String status, @RequestParam(required = false) String direction,
            @RequestParam(defaultValue = "0") int pageIndex, @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam Map<String, String> columns) {
        return inventory.queryMovements(new WarehouseListQuery(projectId, keyword, warehouseId, materialId, status, null, direction, pageIndex, pageSize, columns));
    }
}
