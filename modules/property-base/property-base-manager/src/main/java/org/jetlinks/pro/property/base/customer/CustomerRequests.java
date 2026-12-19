package org.jetlinks.pro.property.base.customer;

import lombok.Getter;
import lombok.Setter;

/** 客户资料与空间内性质分别持久化；起止时间由后端记录。 */
public final class CustomerRequests {
    private CustomerRequests() {}

    @Getter
    @Setter
    public static class Profile {
        private String userId;
        private String customerType;
        private String name;
        private String telephone;
        private String email;
        private String address;
        private String certificateType;
        private String certificateNumber;
        private String creditCode;
        private String legalRepresentative;
        private String registeredAddress;
        private String gender;
        private String birthDate;
        private String customerStatus;
        private String ownerVerification;
        private String customerTags;
        private String backupPhone;
        private String emergencyName;
        private String emergencyRelation;
        private String emergencyPhone;
        private String contactName;
        private String contactTitle;
        private String contactMobile;
        private String industry;
        private String cardNumber;
        private String plateNumbers;
        private String parkingAreaId;
        private String parkingSpaceId;
        private String invoiceType;
        private String invoiceTitle;
        private String taxNumber;
        private String bankName;
        private String bankAccount;
        private String invoiceAddress;
        private String remark;
        private Long version;
        private Account account;
        // 仅用于编辑当前空间记录，不写入共用客户资料。
        private String relationshipId;
        private Long relationshipVersion;
        private String nature;
        private Boolean primaryContact;
        private Boolean primaryPayer;
        private Boolean resident;
        private String ownershipNumber;
        private String moveInDate;
        private String leaseNumber;
        private String leaseStart;
        private String leaseEnd;
        private String faceFileIds;
        private String documentFileIds;
    }

    @Getter
    @Setter
    public static class Link {
        private String spaceId;
        private String nature;
        private Boolean primaryContact;
        private Boolean primaryPayer;
        private Boolean resident;
        private String ownershipNumber;
        private String moveInDate;
        private String leaseNumber;
        private String leaseStart;
        private String leaseEnd;
        private String faceFileIds;
        private String documentFileIds;
    }

    @Getter
    @Setter
    public static class Create extends Profile {
        private String spaceId;

        public Link link() {
            var link = new Link();
            link.setSpaceId(spaceId);
            link.setNature(getNature());
            link.setPrimaryContact(getPrimaryContact());
            link.setPrimaryPayer(getPrimaryPayer());
            link.setResident(getResident());
            link.setOwnershipNumber(getOwnershipNumber());
            link.setMoveInDate(getMoveInDate());
            link.setLeaseNumber(getLeaseNumber());
            link.setLeaseStart(getLeaseStart());
            link.setLeaseEnd(getLeaseEnd());
            link.setFaceFileIds(getFaceFileIds());
            link.setDocumentFileIds(getDocumentFileIds());
            return link;
        }
    }

    @Getter
    @Setter
    public static class Account {
        private String username;
        private boolean existing;
        @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
        private String password;
    }

    public record ImportResult(int count, int createdAccounts) {
        public ImportResult(int count) {
            this(count, 0);
        }
    }
}
