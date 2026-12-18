package org.jetlinks.pro.property.warehouse.entity;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.api.crud.entity.ExtendableEntity;
import org.jetlinks.pro.assets.annotation.Asset;

import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;

@Getter
@Setter
@Asset(type = "space", idProperty = "projectId")
@Table(name = "pm_wh_document", indexes = {
        @Index(name = "idx_pm_wh_doc_scope", columnList = "projectId,kind,status,createdAt"),
        @Index(name = "idx_pm_wh_doc_business", columnList = "projectId,businessType,businessId"),
        @Index(name = "idx_pm_wh_doc_source", columnList = "projectId,sourceDocumentId,status"),
        @Index(name = "idx_pm_wh_doc_warehouse", columnList = "projectId,warehouseId"),
        @Index(name = "idx_pm_wh_doc_target", columnList = "projectId,targetWarehouseId"),
        @Index(name = "idx_pm_wh_doc_supplier", columnList = "projectId,supplierId"),
        @Index(name = "uk_pm_wh_doc_number", columnList = "projectId,number", unique = true)
})
public class WarehouseDocumentEntity extends ExtendableEntity<String> {
    @Column(length = 64, nullable = false) private String projectId;
    @Column(length = 48, nullable = false) private String number;
    @Column(length = 16, nullable = false) private String kind;
    @Column(length = 24) private String businessType;
    @Column(length = 64) private String businessId;
    @Column(length = 128) private String businessNo;
    @Column(length = 16, nullable = false) private String status;
    @Column(length = 64) private String warehouseId;
    @Column(length = 128) private String warehouseName;
    @Column(length = 64) private String targetWarehouseId;
    @Column(length = 128) private String targetWarehouseName;
    @Column(length = 64) private String supplierId;
    @Column(length = 128) private String supplierName;
    @Column(length = 64) private String handlerId;
    @Column(length = 128) private String handlerName;
    @Column(length = 64) private String departmentId;
    @Column(length = 128) private String departmentName;
    @Column(length = 64) private String recipientId;
    @Column(length = 128) private String recipientName;
    @Column(length = 64) private String applicantId;
    @Column(length = 128) private String applicantName;
    @Column(length = 10) private String businessDate;
    @Column(length = 128) private String operatorName;
    @Column(length = 64) private String sourceDocumentId;
    @Column(length = 48) private String sourceDocumentNo;
    @Column(length = 500) private String remark;
    @Column(length = 500) private String rejectionReason;
    @Column(length = 64, nullable = false) private String creatorId;
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(length = 64) private String requestFingerprint;
    @Column(length = 64) private String completedBy;
    @Column(nullable = false) private Long createdAt;
    @Column private Long completedAt;
    @Column(nullable = false) private Integer version;
}
