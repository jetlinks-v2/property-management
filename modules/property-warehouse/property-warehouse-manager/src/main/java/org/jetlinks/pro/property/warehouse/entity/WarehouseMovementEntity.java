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
@Table(name = "pm_wh_movement", indexes = {
        @Index(name = "idx_pm_wh_flow_scope", columnList = "projectId,warehouseId,materialId,createdAt"),
        @Index(name = "idx_pm_wh_flow_business", columnList = "projectId,businessType,businessId"),
        @Index(name = "uk_pm_wh_flow_document", columnList = "documentId,warehouseId,materialId", unique = true)
})
public class WarehouseMovementEntity extends ExtendableEntity<String> {
    @Column(length = 64, nullable = false) private String projectId;
    @Column(length = 64, nullable = false) private String warehouseId;
    @Column(length = 128, nullable = false) private String warehouseName;
    @Column(length = 64, nullable = false) private String materialId;
    @Column(length = 128, nullable = false) private String materialName;
    @Column(length = 32) private String unit;
    @Column(length = 64, nullable = false) private String documentId;
    @Column(length = 48, nullable = false) private String documentNo;
    @Column(length = 16, nullable = false) private String kind;
    @Column(length = 24) private String businessType;
    @Column(length = 64) private String businessId;
    @Column(length = 128) private String businessNo;
    @Column(precision = 22, scale = 6, nullable = false) private BigDecimal beforeQuantity;
    @Column(precision = 22, scale = 6, nullable = false) private BigDecimal quantity;
    @Column(precision = 22, scale = 6, nullable = false) private BigDecimal afterQuantity;
    @Column(length = 128) private String handlerName;
    @Column(length = 128) private String departmentName;
    @Column(length = 128) private String recipientName;
    @Column(length = 128) private String applicantName;
    @Column(length = 10) private String businessDate;
    @Column(length = 128) private String operatorName;
    @Column(nullable = false) private Long createdAt;
}
