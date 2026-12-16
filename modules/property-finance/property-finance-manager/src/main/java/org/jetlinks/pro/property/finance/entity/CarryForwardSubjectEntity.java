package org.jetlinks.pro.property.finance.entity;

import lombok.Getter;
import lombok.Setter;

import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import javax.persistence.*;

/** 同一项目同一科目只归属一个未删除的计划，停用仍占用。 */
@Getter
@Setter
@EnableEntityEvent
@Table(
        name = "pm_fin_carry_subject",
        indexes = {
            @Index(
                    name = "uk_pm_fin_carry_subject",
                    columnList = "projectId,subjectId,activeKey",
                    unique = true),
            @Index(name = "idx_pm_fin_carry_plan_subject", columnList = "planId,deleted")
        })
public class CarryForwardSubjectEntity extends FinanceEntity {
    @Column(length = 64, nullable = false)
    private String projectId;

    @Column(length = 64, nullable = false)
    private String planId;

    @Column(length = 64, nullable = false)
    private String subjectId;

    @Column(length = 16)
    private String activeKey;
}
