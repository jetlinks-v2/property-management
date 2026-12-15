package org.jetlinks.pro.property.finance.service;

import com.alibaba.fastjson.JSON;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.hswebframework.web.authorization.Authentication;
import org.jetlinks.pro.property.base.archive.PropertyHouseContext;
import org.jetlinks.pro.property.base.archive.PropertyHouseCustomer;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.payment.FinanceDocumentNumbers;
import org.jetlinks.pro.property.finance.setting.SettingRules;
import org.springframework.beans.BeanWrapperImpl;

final class ParkingBills {
    private ParkingBills() {}

    static ReceivableEntity create(ParkingBookingEntity booking, StandardEntity standard, String tenant,
            PropertyHouseContext house, PropertyHouseCustomer customer,
            FinancialPeriodControlEntity control, Authentication auth, LocalDate today) {
        var bill = new ReceivableEntity();
        bill.setId(UUID.randomUUID().toString());
        bill.setBillNo(FinanceDocumentNumbers.next("CW"));
        InvoiceCompanyService.init(bill, auth);
        if (!Boolean.TRUE.equals(control.getRequireReceivableReview())) {
            bill.setReviewState("APPROVED");
            bill.setReviewedBy(auth.getUser().getId());
            bill.setReviewedName(FinanceScope.operatorName(auth));
            bill.setReviewedOn(today.toString());
        }
        var amount = booking.getAmount();
        var end = booking.getEndsOn() == null ? booking.getStartsOn() : booking.getEndsOn();
        bill.setProjectId(booking.getProjectId());
        bill.setSpaceId(booking.getSpaceId());
        bill.setFullName(booking.getFullName());
        bill.setTenantId(tenant);
        bill.setSourceType("PARKING");
        bill.setBillKey("PARKING:" + booking.getId());
        bill.setSubjectId(standard.getSubjectId());
        bill.setSubjectName(standard.getSubjectName());
        bill.setStandardId(standard.getId());
        bill.setStandardName(standard.getStandardName());
        bill.setConfigVersion(0);
        bill.setAccountPeriod(today.toString().substring(0, 7));
        bill.setCustomerId(customer.customerId());
        bill.setCustomerRelationshipId(customer.relationshipId());
        bill.setCustomerName(customer.name());
        bill.setPeriodStart(booking.getStartsOn());
        bill.setPeriodEnd(end);
        bill.setCalcStartDate(booking.getStartsOn());
        bill.setCalcEndDate(end);
        bill.setReceivableDate(today.toString());
        bill.setDueDate(today.toString());
        bill.setCalculatedAsOfDate(today.toString());
        bill.setPeriodStatus("CLOSED");
        bill.setMoneyScale(2);
        bill.setFrozen(false);
        bill.setPaymentLocked(false);
        bill.setBankCollectionLocked(false);
        bill.setLateFeeLocked(false);
        bill.setFinancialClosed(false);
        bill.setDiscountLocked(false);
        bill.setChargeLocked(false);
        bill.setSplit(false);
        var bean = new BeanWrapperImpl(bill);
        for (var field : bean.getPropertyDescriptors())
            if (field.getPropertyType() == BigDecimal.class)
                bean.setPropertyValue(field.getName(), BigDecimal.ZERO.setScale(2));
        bill.setPeriodPrincipalAmount(amount);
        bill.setActualReceivableAmount(amount);
        bill.setArrears(amount);
        bill.setRemark(String.join(" / ", booking.getPlate(), booking.getGarage(),
                booking.getSlot() == null ? "临停" : booking.getSlot()));
        var values = new java.util.LinkedHashMap<String, Object>();
        values.put("STANDARD_PRICE", standard.getPrice());
        if (booking.getMonths() != null) values.put("PARKING_MONTHS", booking.getMonths());
        if (booking.getParkingMinutes() != null) {
            values.put("PARKING_MINUTES", booking.getParkingMinutes());
        }
        bill.setSnapshotJson(JSON.toJSONString(Map.of("house", SettingRules.houseSnapshot(house.house()),
                "customer", SettingRules.customerSnapshot(customer), "standard", standard,
                "values", values, "sourceType", "PARKING",
                "parkingBookingId", booking.getId(),
                "parkingInterval", booking.getParkingMinutes() == null ? Map.of()
                        : Map.of("enteredAt", booking.getEnteredAt(), "exitedAt", booking.getExitedAt()))));
        return bill;
    }

    static ReceivableLogEntity log(ReceivableEntity bill, Authentication auth) {
        var log = new ReceivableLogEntity();
        log.setId(UUID.randomUUID().toString());
        log.setProjectId(bill.getProjectId());
        log.setSpaceId(bill.getSpaceId());
        log.setReceivableId(bill.getId());
        log.setOperation("PARKING");
        log.setReason("车位办理生成应收");
        log.setBeforeVersion(0L);
        log.setAfterVersion(0L);
        log.setBeforeJson("{}");
        log.setAfterJson(ReceivableService.auditSnapshot(bill));
        log.setDetailJson("{}");
        log.setOperatorId(auth.getUser().getId());
        log.setOperatorName(FinanceScope.operatorName(auth));
        log.setCreateTime(System.currentTimeMillis());
        return log;
    }
}
