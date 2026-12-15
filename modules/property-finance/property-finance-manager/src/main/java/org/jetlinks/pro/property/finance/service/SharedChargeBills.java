package org.jetlinks.pro.property.finance.service;

import com.alibaba.fastjson.JSON;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.hswebframework.web.authorization.Authentication;
import org.jetlinks.pro.property.base.archive.PropertyHouseContext;
import org.jetlinks.pro.property.base.archive.PropertyHouseCustomer;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.setting.SettingRules;
import org.jetlinks.pro.property.finance.sharedcharge.SharedChargeMode;
import org.jetlinks.pro.property.finance.standard.StandardSnapshots;
import org.springframework.beans.BeanWrapperImpl;

final class SharedChargeBills {
    private SharedChargeBills() {}

    static ReceivableEntity create(SharedChargeEntity batch, SharedChargeLineEntity line, BigDecimal totalArea, String tenant,
            StandardEntity standard, PropertyHouseContext house, PropertyHouseCustomer customer,
            FinancialPeriodControlEntity control, Authentication auth) {
        var bill = new ReceivableEntity();
        bill.setId(UUID.randomUUID().toString());
        InvoiceCompanyService.init(bill, auth);
        if (!Boolean.TRUE.equals(control.getRequireReceivableReview())) {
            bill.setReviewState("APPROVED");
            bill.setReviewedBy(auth.getUser().getId());
            bill.setReviewedName(FinanceScope.operatorName(auth));
            bill.setReviewedOn(LocalDate.now(ZoneId.of("Asia/Shanghai")).toString());
        }
        bill.setProjectId(batch.getProjectId());
        bill.setSpaceId(line.getSpaceId());
        bill.setFullName(line.getFullName());
        bill.setTenantId(tenant);
        bill.setSourceType("SHARED_CHARGE");
        bill.setSharedChargeId(batch.getId());
        bill.setBillKey("SHARED:" + batch.getId() + ":" + line.getSpaceId());
        bill.setSubjectId(batch.getSubjectId());
        bill.setSubjectName(batch.getSubjectName());
        bill.setStandardId(batch.getStandardId());
        bill.setStandardName(batch.getStandardName());
        bill.setConfigVersion(0);
        bill.setAccountPeriod(batch.getPeriodStart().substring(0, 7));
        bill.setCustomerId(customer.customerId());
        bill.setCustomerRelationshipId(customer.relationshipId());
        bill.setCustomerName(customer.name());
        bill.setPeriodStart(batch.getPeriodStart());
        bill.setPeriodEnd(batch.getPeriodEnd());
        bill.setCalcStartDate(batch.getPeriodStart());
        bill.setCalcEndDate(batch.getPeriodEnd());
        bill.setReceivableDate(batch.getReceivableDate());
        bill.setDueDate(batch.getDueDate());
        bill.setCalculatedAsOfDate(LocalDate.now(ZoneId.of("Asia/Shanghai")).toString());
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
        bill.setPeriodPrincipalAmount(line.getAmount());
        bill.setActualReceivableAmount(line.getAmount());
        bill.setArrears(line.getAmount());
        var frozen = JSON.parseObject(JSON.toJSONString(standard), StandardEntity.class);
        frozen.setChargeRoundType(2);
        frozen.setMantissa(0);
        var mode = SharedChargeMode.valueOf(batch.getMode());
        frozen.setVariablesSnapshotJson(StandardSnapshots.variables(mode.formula().variablesSnapshot()));
        var values = new LinkedHashMap<String, BigDecimal>();
        if (mode == SharedChargeMode.SHARED_FIXED) {
            values.put("SHARED_FIXED_PRICE", batch.getPrice());
        } else {
            if (mode == SharedChargeMode.SHARED_USAGE) {
                values.put("SHARED_USAGE", batch.getUsage());
                values.put("STANDARD_PRICE", batch.getPrice());
            } else {
                values.put("SHARED_TOTAL_AMOUNT", batch.getAmount());
            }
            values.put("SHARED_HOUSE_AREA", line.getBuildingArea());
            values.put("SHARED_TOTAL_AREA", totalArea);
        }
        values.put(SharedChargeMode.AMOUNT_VARIABLE, line.getAmount());
        bill.setSnapshotJson(JSON.toJSONString(Map.of(
                "house", SettingRules.houseSnapshot(house.house()), "customer", SettingRules.customerSnapshot(customer),
                "standard", frozen, "values", values,
                "sourceType", "SHARED_CHARGE", "sharedChargeId", batch.getId(), "sharedChargeNo", batch.getBillNo())));
        return bill;
    }

    static ReceivableLogEntity log(ReceivableEntity bill, Authentication auth) {
        var log = new ReceivableLogEntity();
        log.setId(UUID.randomUUID().toString());
        log.setProjectId(bill.getProjectId());
        log.setSpaceId(bill.getSpaceId());
        log.setReceivableId(bill.getId());
        log.setOperation("SHARED_CHARGE");
        log.setReason("公摊计费生成应收");
        log.setBeforeVersion(0L);
        log.setAfterVersion(0L);
        log.setBeforeJson("{}");
        log.setAfterJson(ReceivableService.auditSnapshot(bill));
        log.setDetailJson(JSON.toJSONString(Map.of("sharedChargeId", bill.getSharedChargeId())));
        log.setOperatorId(auth.getUser().getId());
        log.setOperatorName(FinanceScope.operatorName(auth));
        log.setCreateTime(System.currentTimeMillis());
        return log;
    }
}
