package org.jetlinks.pro.property.base.excel;

import java.util.List;
import java.util.Set;

/** 三种填写表与新增表单一致；内部ID仅在后端完成匹配后进入领域请求。 */
public final class ArchiveImportSchema {
    private static final Set<String> REQUIRED =
            Set.of(
                    "spacePath",
                    "houseType",
                    "houseState",
                    "parkingNature",
                    "commonUse",
                    "billingArea",
                    "personName",
                    "companyName",
                    "telephone",
                    "moveInDate",
                    "entryDate",
                    "initialPassword",
                    "confirmPassword",
                    "companyTelephone",
                    "nature");

    public static final List<String> HOUSE_SHEETS = List.of("房间", "公区", "车位");
    public static final String EXAMPLE = "【示例，请删除】";

    private ArchiveImportSchema() {}

    public static boolean required(String column) {
        return REQUIRED.contains(column);
    }

    public static String customerType(String type) {
        if (!"person".equals(type) && !"company".equals(type))
            throw ArchiveExcel.failure("customer_type");
        return type;
    }

    public static List<String> columns(String type) {
        return switch (type) {
            case "house", "房间" ->
                    List.of(
                            "spacePath",
                            "houseType",
                            "houseState",
                            "billingArea",
                            "buildingArea",
                            "insideArea",
                            "remark");
            case "公区" -> List.of("spacePath", "commonUse", "billingArea", "remark");
            case "车位" -> List.of("spacePath", "parkingNature", "billingArea", "remark");
            case "person" ->
                    List.of(
                            "spacePath", "personName", "gender", "birthDate",
                            "customerStatus", "ownerVerification", "customerTags", "telephone",
                            "backupPhone", "emergencyPerson", "emergencyRelation", "emergencyPhone",
                            "email", "address", "certificateType", "certificateNumber",
                            "cardNumber", "personalPlates", "parkingArea", "parkingSpace",
                            "invoiceType", "invoiceTitle", "remark", "nature",
                            "resident", "ownershipNumber", "primaryPayer", "moveInDate",
                            "leaseNumber", "leaseStart", "leaseEnd",
                            "loginName", "initialPassword", "confirmPassword");
            case "company" ->
                    List.of(
                            "spacePath", "companyName", "industry", "customerStatus",
                            "ownerVerification", "customerTags", "contactName", "contactTitle",
                            "contactMobile", "companyTelephone", "emergencyName", "companyEmergencyPhone",
                            "email", "businessAddress", "creditCode", "legalRepresentative",
                            "registeredAddress", "invoiceType", "companyInvoiceTitle", "taxNumber",
                            "bankName", "bankAccount", "invoiceAddress", "plateNumbers",
                            "cardNumber", "remark", "primaryPayer", "entryDate",
                            "leaseNumber", "leaseStart", "leaseEnd",
                            "loginName", "initialPassword", "confirmPassword");
            default -> throw ArchiveExcel.failure("customer_type");
        };
    }
}
