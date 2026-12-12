package org.jetlinks.pro.property.warehouse.entity;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.api.crud.entity.ExtendableEntity;
import org.jetlinks.pro.assets.annotation.Asset;

import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;

import java.math.BigDecimal;

@Getter
@Setter
@Asset(type = "space", idProperty = "projectId")
@Table(name = "pm_wh_stock", indexes = {
        @Index(name = "uk_pm_wh_stock_balance", columnList = "projectId,warehouseId,materialId", unique = true),
        @Index(name = "idx_pm_wh_stock_project", columnList = "projectId,materialId")
})
public class WarehouseStockEntity extends ExtendableEntity<String> {
    @Column(length = 64, nullable = false) private String projectId;
    @Column(length = 64, nullable = false) private String warehouseId;
    @Column(length = 64, nullable = false) private String materialId;
    @Column(precision = 22, scale = 6, nullable = false) private BigDecimal quantity;
    @Column(nullable = false) private Long updatedAt;
}
