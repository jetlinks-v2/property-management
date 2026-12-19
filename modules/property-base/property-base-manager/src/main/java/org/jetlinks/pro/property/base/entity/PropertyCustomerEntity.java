package org.jetlinks.pro.property.base.entity;

import lombok.Getter;
import lombok.Setter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;
import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;

/** 项目内独立客户主档；平台账号按需开通。 */
@Getter
@Setter
@EnableEntityEvent
@Table(
        name = "pm_customer",
        indexes =
                @Index(
                        name = "uk_pm_customer_user",
                        columnList = "projectId,userId",
                        unique = true))
public class PropertyCustomerEntity extends ArchiveEntity {
    @Column(length = 64, nullable = false)
    private String projectId;

    @Column(length = 64)
    private String userId;

    @Column(length = 128)
    private String accountName;

    @Column(length = 12)
    private String gender;
    @Column(length = 10)
    private String birthDate;
    @Column(length = 16)
    private String customerStatus;
    // 仅记录档案展示状态，登录和房屋访问仍按实际账号绑定校验。
    @Column(length = 16)
    private String ownerVerification;
    @Column(length = 256)
    private String customerTags;
    @Column(length = 64)
    private String backupPhone;
    @Column(length = 128)
    private String emergencyName;
    @Column(length = 64)
    private String emergencyRelation;
    @Column(length = 64)
    private String emergencyPhone;
    @Column(length = 128)
    private String contactName;
    @Column(length = 128)
    private String contactTitle;
    @Column(length = 64)
    private String contactMobile;
    @Column(length = 128)
    private String industry;
    @Column(length = 128)
    private String cardNumber;
    @Column(length = 256)
    private String plateNumbers;
    @Column(length = 64)
    private String parkingAreaId;
    @Column(length = 64)
    private String parkingSpaceId;
    @Column(length = 512)
    private String parkingNumbers;
    @Column(length = 32)
    private String invoiceType;
    @Column(length = 256)
    private String invoiceTitle;
    @Column(length = 128)
    private String taxNumber;
    @Column(length = 128)
    private String bankName;
    @Column(length = 128)
    private String bankAccount;
    @Column(length = 512)
    private String invoiceAddress;
    @Column(length = 1000)
    private String remark;

    @Column(length = 16, nullable = false)
    private String customerType;

    @Column(length = 128, nullable = false)
    private String name;

    @Column(length = 64, nullable = false)
    private String telephone;

    @Column(length = 256)
    private String email;

    @Column(length = 512)
    private String address;

    @Column(length = 64)
    private String certificateType;

    @Column(length = 128)
    private String certificateNumber;

    @Column(length = 128)
    private String creditCode;

    @Column(length = 128)
    private String legalRepresentative;

    @Column(length = 512)
    private String registeredAddress;

    @Override
    @JsonIgnore(false)
    public Boolean getDeleted() {
        return super.getDeleted();
    }
}
