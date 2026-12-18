package org.jetlinks.pro.property.finance.entity;

import com.alibaba.fastjson.annotation.JSONField;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

import lombok.Getter;
import lombok.Setter;

import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import java.math.BigDecimal;

import javax.persistence.*;

/** 自动应收保存独立计算快照和财务事实；稳定账期身份在逻辑删除后仍保留。 */
@Getter
@Setter
@EnableEntityEvent
@Table(
        name = "pm_fin_receivable",
        indexes = {
            @Index(name = "uk_pm_fin_recv_bill_key", columnList = "billKey", unique = true),
            @Index(
                    name = "idx_pm_fin_recv_scope",
                    columnList = "projectId,spaceId,subjectId,deleted"),
            @Index(name = "idx_pm_fin_recv_customer", columnList = "customerId,deleted"),
            @Index(name = "idx_pm_fin_recv_source", columnList = "sourceReceivableId,deleted"),
            @Index(name = "idx_pm_fin_recv_shared", columnList = "sharedChargeId,deleted")
        })
public class ReceivableEntity extends FinanceEntity {
    /** 新账仅初始化必填金额。本金由计费或导入确定，核销金额仅在实际核销后写入。 */
    public static ReceivableEntity newBill() {
        var row = new ReceivableEntity();
        var zero = BigDecimal.ZERO.setScale(2);
        row.setAdjustmentAmount(zero);
        row.setAssessmentAmount(zero);
        row.setTemporaryDispatchAmount(zero);
        row.setFeeReductionAmount(zero);
        row.setAccruedLateFeeAmount(zero);
        row.setLateFeeReductionAmount(zero);
        row.setFinalLateFeeAmount(zero);
        row.setActualReceivableAmount(zero);
        row.setPaidAmount(zero);
        row.setArrears(zero);
        row.setInvoiceOccupiedAmount(zero);
        row.setPaymentOccupiedAmount(zero);
        return row;
    }

    /** 对外业务单号；不用于替换账务关联和幂等主键。 */
    @Column(length = 40, unique = true)
    private String billNo;

    /** 系统任务只能恢复落账时冻结的租户，不能从定时器调用者继承身份。 */
    @JsonIgnore
    @Column(length = 64)
    private String tenantId;

    /** 历史空值表示未审核；按钮审核独立于已取消的流程审批。 */
    @Column(length = 16)
    private String reviewState = "PENDING";

    @Column(length = 10)
    private String reviewedOn;

    @Column(length = 64)
    private String reviewedBy;

    @Column(length = 128)
    private String reviewedName;

    @Column(length = 1000)
    private String reviewReason;

    /** 根账按设置和自然账期标识；拆分子账使用来源账单及序号，均由后端生成。 */
    @Column(length = 160, nullable = false)
    @JsonIgnore
    private String billKey;

    @Column(length = 64)
    private String sourceReceivableId;

    @Column(length = 64)
    private String sharedChargeId;

    @Column(length = 64, nullable = false)
    private String projectId;

    @Column(length = 64, nullable = false)
    private String spaceId;

    @Column(length = 2000, nullable = false)
    private String fullName;

    @Column(length = 64, nullable = false)
    private String subjectId;

    @Column(length = 100, nullable = false)
    private String subjectName;

    @Column(length = 64, nullable = false)
    private String standardId;

    @Column(length = 30, nullable = false)
    private String standardName;

    // 历史应收不依赖当前收费设置，不能伪造设置ID。
    @Column(length = 64)
    private String settingId;

    @Column(length = 32)
    private String sourceType;

    @Column(length = 64)
    private String importId;

    @Column(length = 7)
    private String accountPeriod;

    @Column(length = 100)
    @JsonIgnore
    private String contractCode;

    @Column(length = 1000)
    private String remark;

    @Column(nullable = false)
    private Integer configVersion;

    @Column(length = 64, nullable = false)
    private String customerId;

    @Column(length = 64, nullable = false)
    private String customerRelationshipId;

    @Column(length = 128, nullable = false)
    private String customerName;

    @Column(length = 10, nullable = false)
    private String periodStart;

    @Column(length = 10, nullable = false)
    private String periodEnd;

    @Column(length = 10, nullable = false)
    private String calcStartDate;

    @Column(length = 10, nullable = false)
    private String calcEndDate;

    /** 独立应收业务日；历史无法确认时为空，不能以到期日或迁移当日代替。 */
    @Column(length = 10)
    private String receivableDate;

    @Column(length = 10, nullable = false)
    private String dueDate;

    @JsonIgnore
    @Column(length = 10, nullable = false)
    private String calculatedAsOfDate;

    @Column(length = 20, nullable = false)
    private String periodStatus;

    @JsonIgnore
    @Column(length = 60000, nullable = false)
    private String snapshotJson;

    @Column(nullable = false)
    private Integer moneyScale;

    @Column(nullable = false)
    private Boolean frozen;

    @Column(nullable = false)
    private Boolean paymentLocked;

    @Column(nullable = false)
    private Boolean bankCollectionLocked;

    @Column(nullable = false)
    private Boolean lateFeeLocked;

    @Column(nullable = false)
    private Boolean financialClosed;

    // 可空兼容已出账数据；null与false均表示未占用，新账明确写false。
    @Column private Boolean discountLocked;
    @Column private Boolean chargeLocked;
    @Column private Boolean split;

    @Column(length = 10)
    private String paidDate;

    // 沿用已入账数据的物理列，完整账期本金仅用于内部核算。
    @JsonIgnore
    @JSONField(alternateNames = {"contractReceivableAmount"})
    @Column(name = "contract_receivable_amount", precision = 20, scale = 2, nullable = false)
    private BigDecimal periodPrincipalAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal adjustmentAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal assessmentAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal temporaryDispatchAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal feeReductionAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal accruedLateFeeAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal lateFeeReductionAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal finalLateFeeAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal actualReceivableAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal paidAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal arrears;

    @Column(precision = 20, scale = 2)
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal writeOffAmount;

    @Column(precision = 20, scale = 2)
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal beforeWriteOffAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal invoiceOccupiedAmount;

    @JsonSerialize(using = ToStringSerializer.class)
    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal paymentOccupiedAmount;
}
