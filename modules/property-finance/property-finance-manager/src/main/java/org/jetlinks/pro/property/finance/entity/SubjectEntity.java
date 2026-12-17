package org.jetlinks.pro.property.finance.entity;

import lombok.Getter;
import lombok.Setter;

import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;

/** 组织共享科目或单个项目独占的内置科目，账单独立保留历史快照。 */
@Getter
@Setter
@EnableEntityEvent
@Table(
        name = "pm_fin_subject",
        indexes = {
            @Index(name = "uk_pm_fin_builtin_name", columnList = "projectId,nameKey", unique = true),
            @Index(name = "uk_pm_fin_subject_code", columnList = "code", unique = true),
            @Index(
                    name = "uk_pm_fin_subject_name",
                    columnList = "organizationId,nameKey",
                    unique = true)
        })
public class SubjectEntity extends FinanceEntity {
    @Column(length = 64)
    private String organizationId;

    /** 项目内置科目独占，不挂组织，不参与组织下发。 */
    @Column(length = 64)
    private String projectId;

    @Column(length = 40)
    private String builtinCode;

    @Column(length = 20, nullable = false)
    private String code;

    @Column(length = 100, nullable = false)
    private String name;

    @Column(length = 100)
    private String nameKey;

    @Column(length = 64, nullable = false)
    private String feeType;

    @Column(nullable = false)
    private Boolean enabled;

    @Column(length = 64, nullable = false)
    private String arrearsConfigId;

    @Column(length = 250)
    private String remark;
}
