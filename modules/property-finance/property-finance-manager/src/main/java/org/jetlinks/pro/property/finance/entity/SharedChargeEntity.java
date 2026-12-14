package org.jetlinks.pro.property.finance.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.math.BigDecimal;
import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Table(name = "pm_fin_shared_charge", indexes = {
    @Index(name = "idx_pm_fin_shared_project", columnList = "projectId,createTime")
})
public class SharedChargeEntity extends FinanceEntity {
    @Column(length = 40, nullable = false, unique = true)
    private String billNo;
    @Column(length = 64, nullable = false)
    private String projectId;
    @Column(length = 64, nullable = false)
    private String subjectId;
    @Column(length = 100, nullable = false)
    private String subjectName;
    @Column(length = 64, nullable = false)
    private String standardId;
    @Column(length = 30, nullable = false)
    private String standardName;
    @Column(length = 24, nullable = false)
    private String mode;
    @Column(length = 4000, nullable = false)
    private String formula;
    @Column(length = 10, nullable = false)
    private String periodStart;
    @Column(length = 10, nullable = false)
    private String periodEnd;
    @Column(length = 10, nullable = false)
    private String receivableDate;
    @Column(length = 10, nullable = false)
    private String dueDate;
    @Column(precision = 20, scale = 2, nullable = false)
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal amount;
    @Column(precision = 21, scale = 3)
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal usage;
    @Column(precision = 20, scale = 2)
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal price;
    @Column(nullable = false)
    private Integer houseCount;
    @Column(nullable = false)
    private Integer receivableCount;
    @JsonIgnore
    @Column(length = 64, nullable = false)
    private String fingerprint;
}
