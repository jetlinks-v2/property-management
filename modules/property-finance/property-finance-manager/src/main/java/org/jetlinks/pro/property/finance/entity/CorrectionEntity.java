package org.jetlinks.pro.property.finance.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

import lombok.Getter;
import lombok.Setter;

import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import java.math.BigDecimal;

import javax.persistence.*;

/** 核销和返销审批快照，按项目与房屋隔离。 */
@Getter
@Setter
@EnableEntityEvent
@Table(name = "pm_fin_correction", indexes = {
    @Index(name = "idx_fin_correction_pending", columnList = "projectId,kind,sourceKey,status"),
    @Index(name = "idx_fin_correction_space", columnList = "projectId,spaceId")
})
public class CorrectionEntity extends FinanceEntity {
    @Column(length = 64, nullable = false) private String projectId;
    @Column(length = 64, nullable = false) private String spaceId;
    @Column(length = 20, nullable = false) private String kind;
    @Column(length = 100, nullable = false) private String sourceKey;
    @Column(length = 64, nullable = false) private String sourceId;
    @Column(length = 20, nullable = false) private String sourceType;
    @Column(length = 64, nullable = false) private String sourceNo;
    @Column(length = 20, nullable = false) private String status;
    @Column(length = 500, nullable = false) private String reason;
    @Column(length = 64) private String applicantId;
    @Column(length = 128) private String applicant;
    @Column(length = 64) private String reviewerId;
    @Column(length = 128) private String reviewer;
    @Column(length = 500) private String reviewReason;
    @Column(length = 30) private String reviewedAt;
    @Column(length = 30) private String submittedAt;
    @Column(length = 64) @JsonIgnore private String fingerprint;
    @Column(length = 100000) private String detailJson;
    @Column(precision = 20, scale = 2) @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal amount;
}
