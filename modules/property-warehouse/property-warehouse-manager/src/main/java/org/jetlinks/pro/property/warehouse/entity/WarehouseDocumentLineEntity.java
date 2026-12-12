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
@Table(name = "pm_wh_document_line", indexes = {
        @Index(name = "uk_pm_wh_doc_material", columnList = "documentId,materialId", unique = true),
        @Index(name = "idx_pm_wh_line_material", columnList = "projectId,materialId")
})
public class WarehouseDocumentLineEntity extends ExtendableEntity<String> {
    @Column(length = 64, nullable = false) private String projectId;
    @Column(length = 64, nullable = false) private String documentId;
    @Column(length = 64, nullable = false) private String materialId;
    @Column(length = 64, nullable = false) private String materialCode;
    @Column(length = 128, nullable = false) private String materialName;
    @Column(length = 128) private String spec;
    @Column(length = 32) private String unit;
    @Column(precision = 22, scale = 6, nullable = false) private BigDecimal quantity;
    @Column(precision = 22, scale = 6) private BigDecimal unitPrice;
    @Column(precision = 22, scale = 6) private BigDecimal expectedQuantity;
}
