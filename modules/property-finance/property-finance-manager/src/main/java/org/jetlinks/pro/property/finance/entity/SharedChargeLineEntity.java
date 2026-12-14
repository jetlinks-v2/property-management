package org.jetlinks.pro.property.finance.entity;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.math.BigDecimal;
import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.api.crud.entity.ExtendableEntity;
import org.jetlinks.pro.assets.annotation.Asset;

@Getter
@Setter
@Asset(type = "space", idProperty = "spaceId")
@Table(name = "pm_fin_shared_charge_line", indexes = {
    @Index(name = "idx_pm_fin_shared_line_batch", columnList = "batchId,spaceId"),
    @Index(name = "idx_pm_fin_shared_line_scope", columnList = "projectId,subjectId,spaceId,periodStart,periodEnd")
})
public class SharedChargeLineEntity extends ExtendableEntity<String> {
    @Column(length = 64, nullable = false)
    private String batchId;
    @Column(length = 64, nullable = false)
    private String projectId;
    @Column(length = 64, nullable = false)
    private String subjectId;
    @Column(length = 64, nullable = false)
    private String spaceId;
    @Column(length = 2000, nullable = false)
    private String fullName;
    @Column(length = 64, nullable = false)
    private String relationshipId;
    @Column(length = 128, nullable = false)
    private String customerName;
    @Column(length = 10, nullable = false)
    private String periodStart;
    @Column(length = 10, nullable = false)
    private String periodEnd;
    @Column(precision = 20, scale = 2)
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal buildingArea;
    @Column(precision = 20, scale = 2, nullable = false)
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal amount;
    @Column(length = 64)
    private String receivableId;
    @Column(length = 40)
    private String receivableNo;
}
