package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;
import static org.jetlinks.pro.property.finance.service.InvoiceCompanyService.*;

import com.alibaba.fastjson.JSON;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.*;
import org.hswebframework.web.authorization.Authentication;
import org.jetlinks.pro.assets.*;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.payment.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static org.jetlinks.pro.property.finance.service.CorrectionService.*;
import org.springframework.beans.BeanUtils;

@Service
@RequiredArgsConstructor
class WriteOffLedger {
    private final ReactiveRepository<ReceivableEntity, String> bills;
    private final ReactiveRepository<ReceivableLogEntity, String> logs;
    private final FinancialPeriodGate periods;

    Mono<Plan> prepare(String project, String id) {
        return bills.createQuery().setParam(locked()).where("projectId", project).and("id", id)
                .and("deleted", false).fetchOne().switchIfEmpty(Mono.error(error("receivable_not_found", 404)))
                .flatMap(row -> permission(row.getSpaceId())
                        .then(periods.assertOpen(project, LocalDate.parse(row.getReceivableDate() == null ? row.getCalcEndDate() : row.getReceivableDate())))
                        .then(Mono.fromSupplier(() -> plan(row))));
    }

    private Plan plan(ReceivableEntity row) {
        if (!"APPROVED".equals(row.getReviewState()) || row.getWriteOffAmount() != null
                || Boolean.TRUE.equals(row.getFinancialClosed()) || Boolean.TRUE.equals(row.getFrozen())
                || Boolean.TRUE.equals(row.getSplit()) || Boolean.TRUE.equals(row.getPaymentLocked())
                || Boolean.TRUE.equals(row.getBankCollectionLocked()) || Boolean.TRUE.equals(row.getDiscountLocked())
                || Boolean.TRUE.equals(row.getChargeLocked()) || row.getInvoiceOccupiedAmount().signum() > 0
                || row.getPaymentOccupiedAmount().signum() > 0 || row.getArrears().signum() <= 0
                || row.getActualReceivableAmount().subtract(row.getPaidAmount()).compareTo(row.getArrears()) != 0)
            throw error("write_off_blocked", 409);
        var info = new Preview(PaymentRules.digest(JSON.toJSONString(row)), row.getBillNo(), row.getFullName(),
                row.getCustomerName(), row.getArrears().toPlainString(),
                List.of(new Item(row.getBillNo(), row.getSubjectName(), row.getActualReceivableAmount().toPlainString(),
                        row.getPaidAmount().toPlainString(), row.getReceivableDate())), List.of());
        return new Plan(row.getId(), row.getSpaceId(), info, (app, auth) -> persist(row, app, auth));
    }

    private Mono<Void> persist(ReceivableEntity row, CorrectionEntity app, Authentication auth) {
        var after = new ReceivableEntity();
        BeanUtils.copyProperties(row, after);
        after.setWriteOffAmount(row.getArrears());
        after.setBeforeWriteOffAmount(row.getActualReceivableAmount());
        after.setActualReceivableAmount(row.getPaidAmount());
        after.setArrears(BigDecimal.ZERO.setScale(2));
        after.setLateFeeLocked(true);
        after.setChargeLocked(true);
        after.setVersion(row.getVersion() + 1);
        var log = new ReceivableLogEntity();
        log.setId(UUID.randomUUID().toString());
        log.setProjectId(row.getProjectId());
        log.setReceivableId(row.getId());
        log.setSpaceId(row.getSpaceId());
        log.setOperation("WRITE_OFF");
        log.setReason(app.getReason());
        log.setOperatorId(auth.getUser().getId());
        log.setOperatorName(FinanceScope.operatorName(auth));
        log.setCreateTime(System.currentTimeMillis());
        log.setBeforeVersion(row.getVersion());
        log.setAfterVersion(after.getVersion());
        log.setBeforeJson(JSON.toJSONString(row));
        log.setAfterJson(JSON.toJSONString(after));
        return audit(bills.createUpdate(), auth, row.getVersion())
                .set("writeOffAmount", after.getWriteOffAmount())
                .set("beforeWriteOffAmount", after.getBeforeWriteOffAmount())
                .set("actualReceivableAmount", after.getActualReceivableAmount())
                .set("arrears", after.getArrears()).set("chargeLocked", true).set("lateFeeLocked", true)
                .where("id", row.getId()).and("projectId", row.getProjectId())
                .and("version", row.getVersion()).and("deleted", false).execute()
                .flatMap(SubjectService::changed).then(logs.insert(log)).then();
    }
}
