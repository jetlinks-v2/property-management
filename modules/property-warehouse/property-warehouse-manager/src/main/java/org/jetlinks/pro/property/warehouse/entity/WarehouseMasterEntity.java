package org.jetlinks.pro.property.warehouse.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;
import org.hswebframework.ezorm.rdb.mapping.annotation.ColumnType;
import org.hswebframework.ezorm.rdb.mapping.annotation.JsonCodec;
import org.hswebframework.web.api.crud.entity.ExtendableEntity;
import org.jetlinks.pro.assets.annotation.Asset;

import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;
import javax.persistence.Transient;
import java.math.BigDecimal;
import java.sql.JDBCType;
import java.util.Map;

/** 仓储基础档案的资产权限归属业务项目。历史引用使用记录 ID，编码可以维护。 */
@Getter
@Setter
@Asset(type = "space", idProperty = "projectId")
@Table(name = "pm_warehouse_master", indexes = {
    @Index(name = "uk_pm_wh_master_code", columnList = "projectId,kind,code,activeKey", unique = true),
    @Index(name = "idx_pm_wh_master_scope", columnList = "projectId,kind,deleted"),
    @Index(name = "idx_pm_wh_master_category", columnList = "categoryId,deleted")
})
public class WarehouseMasterEntity extends ExtendableEntity<String> {
    @Column(length = 128, nullable = false, updatable = false)
    private String projectId;

    @Column(length = 32, nullable = false, updatable = false)
    private String kind;

    @Column(length = 64, nullable = false)
    private String code;

    @Column(length = 128, nullable = false)
    private String name;

    @Column(nullable = false)
    private Boolean enabled;

    @Column(length = 64)
    private String categoryId;

    @Transient
    private String categoryName;

    @Transient
    private Long lastSupplyAt;

    @Column(length = 64)
    private String supplierCategory;

    @Column(length = 128)
    private String contact;

    @Column(length = 64)
    private String telephone;

    @Column(length = 512)
    private String address;

    @Column(length = 128)
    private String managerId;

    @Column(length = 128)
    private String managerName;

    @Column(precision = 20, scale = 6)
    private BigDecimal area;

    @Column(length = 128)
    private String spec;

    @Column(length = 32)
    private String unit;

    @Column(precision = 20, scale = 6)
    private BigDecimal safetyQuantity;

    @Column(precision = 20, scale = 6)
    private BigDecimal referencePrice;

    @Column(length = 1024)
    private String remark;

    @Column(nullable = false)
    private Integer version;

    @Column
    @JsonCodec
    @ColumnType(jdbcType = JDBCType.LONGVARCHAR, javaType = String.class)
    private Map<String, Map<String, Object>> templates;

    @JsonIgnore
    @Column(nullable = false)
    private Boolean deleted;

    /** 未删除档案共用同一标记，删除后换成该记录 ID 以释放唯一编码。 */
    @JsonIgnore
    @Column(length = 64, nullable = false)
    private String activeKey;
}
