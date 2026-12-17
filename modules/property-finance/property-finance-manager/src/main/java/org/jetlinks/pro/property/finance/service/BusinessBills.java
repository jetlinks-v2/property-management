package org.jetlinks.pro.property.finance.service;

import com.alibaba.fastjson.JSON;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.hswebframework.web.authorization.Authentication;
import org.jetlinks.pro.property.finance.business.BusinessReceivables.*;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.payment.FinanceDocumentNumbers;
import org.jetlinks.pro.property.finance.receivable.ReceivableView;
import org.jetlinks.pro.property.finance.setting.SettingRules;

final class BusinessBills {
    private BusinessBills() {}

    static ReceivableEntity create(String tenant, String key, String fingerprint, Submission request,
            BusinessChargeRules.Quote quote, FinancialPeriodControlEntity control,
            Authentication auth, LocalDate today) {
        var standard = quote.standard();
        var customer = quote.customer();
        var bill = new ReceivableEntity();
        bill.setId(UUID.randomUUID().toString());
        bill.setBillNo(FinanceDocumentNumbers.next("YS"));
        InvoiceCompanyService.init(bill, auth);
        if (!Boolean.TRUE.equals(control.getRequireReceivableReview())) {
            bill.setReviewState("APPROVED");
            bill.setReviewedBy(auth.getUser().getId());
            bill.setReviewedName(FinanceScope.operatorName(auth));
            bill.setReviewedOn(today.toString());
        }
        bill.setProjectId(standard.getProjectId());
        bill.setSpaceId(quote.house().spaceId());
        bill.setFullName(quote.house().fullName());
        bill.setTenantId(tenant);
        bill.setSourceType(request.businessType());
        bill.setBillKey(key);
        bill.setSubjectId(standard.getSubjectId());
        bill.setSubjectName(standard.getSubjectName());
        bill.setStandardId(standard.getId());
        bill.setStandardName(standard.getStandardName());
        bill.setConfigVersion(0);
        bill.setAccountPeriod(today.toString().substring(0, 7));
        bill.setCustomerId(customer.customerId());
        bill.setCustomerRelationshipId(customer.relationshipId());
        bill.setCustomerName(customer.name());
        bill.setPeriodStart(today.toString());
        bill.setPeriodEnd(today.toString());
        bill.setCalcStartDate(today.toString());
        bill.setCalcEndDate(today.toString());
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
        var zero = BigDecimal.ZERO.setScale(2);
        bill.setAdjustmentAmount(zero);
        bill.setAssessmentAmount(zero);
        bill.setTemporaryDispatchAmount(zero);
        bill.setFeeReductionAmount(zero);
        bill.setAccruedLateFeeAmount(zero);
        bill.setLateFeeReductionAmount(zero);
        bill.setFinalLateFeeAmount(zero);
        bill.setPaidAmount(zero);
        bill.setInvoiceOccupiedAmount(zero);
        bill.setPaymentOccupiedAmount(zero);
        var total = new BigDecimal(quote.preview().totalAmount());
        bill.setPeriodPrincipalAmount(total);
        bill.setActualReceivableAmount(total);
        bill.setArrears(total);
        bill.setRemark(request.remark());
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("house", SettingRules.houseSnapshot(quote.house()));
        snapshot.put("customer", SettingRules.customerSnapshot(customer));
        snapshot.put("standard", standard);
        snapshot.put("values", quote.values());
        snapshot.put("sourceType", request.businessType());
        snapshot.put("businessId", request.businessId());
        snapshot.put("businessNo", request.businessNo());
        snapshot.put("requestId", request.requestId());
        snapshot.put("fingerprint", fingerprint);
        snapshot.put("serviceAmount", quote.preview().serviceAmount());
        snapshot.put("materialAmount", quote.preview().materialAmount());
        bill.setSnapshotJson(JSON.toJSONString(snapshot));
        return bill;
    }

    static Bill view(ReceivableEntity row) {
        var data = JSON.parseObject(row.getSnapshotJson());
        return new Bill(row.getId(), row.getBillNo(), data.getString("businessId"),
                data.getString("businessNo"), data.getString("requestId"), row.getStandardName(),
                row.getActualReceivableAmount().toPlainString(), row.getPaidAmount().toPlainString(),
                row.getArrears().toPlainString(), ReceivableView.of(row, false).getPayStatus(),
                row.getPaidDate(), row.getReviewState());
    }

    static ReceivableLogEntity log(ReceivableEntity bill, Authentication auth) {
        var log = new ReceivableLogEntity();
        log.setId(UUID.randomUUID().toString());
        log.setProjectId(bill.getProjectId());
        log.setSpaceId(bill.getSpaceId());
        log.setReceivableId(bill.getId());
        log.setOperation(bill.getSourceType());
        log.setReason("有偿报事生成应收");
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
