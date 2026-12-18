package org.jetlinks.pro.property.warehouse.api;

import org.hswebframework.web.api.crud.entity.PagerResult;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** 调用模块先校验业务单据和处理人权限，从单据获取项目和来源，沿用当前登录上下文。 */
public interface WarehouseIssueService {
    Flux<Warehouse> listWarehouses(String projectId, String name);

    Mono<PagerResult<Material>> queryMaterials(String projectId, String warehouseId, String materialName,
                                               String categoryId, int pageIndex, int pageSize);

    /** 同一次领料重试必须沿用原 clientRequestId，独立领料使用新 UUID。 */
    Mono<Receipt> issue(Request request);

    Mono<PagerResult<Receipt>> queryIssues(String projectId, WarehouseIssueSource businessType,
                                           String businessId, int pageIndex, int pageSize);

    record Warehouse(String id, String name, String address, String managerName) {}

    record Material(String materialId, String materialName, String categoryName, String spec,
                    String unit, BigDecimal quantity, BigDecimal referencePrice) {}

    record Line(String materialId, BigDecimal quantity) {}

    record Request(String projectId, String warehouseId, WarehouseIssueSource businessType,
                   String businessId, String businessNo, UUID clientRequestId, String remark, List<Line> lines) {}

    record Receipt(String documentId, String documentNo, WarehouseIssueSource businessType,
                   String businessId, String businessNo, String warehouseId, String warehouseName,
                   String recipientName, String handlerName, String status, Long completedAt, String remark,
                   BigDecimal referenceAmount, BigDecimal netAmount, List<Item> lines) {}

    /** remainingQuantity 是本次出库后的库存快照，netQuantity 只扣除已办结退库。 */
    record Item(String materialId, String materialName, String spec, String unit, BigDecimal quantity,
                BigDecimal unitPrice, BigDecimal amount, BigDecimal remainingQuantity,
                BigDecimal returnedQuantity, BigDecimal netQuantity, BigDecimal netAmount) {}
}
    /** businessType 必填，报事调用方传 REPAIR。businessNo 仅用于台账展示和搜索，可省略。 */
