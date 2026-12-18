package org.jetlinks.pro.property.finance.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.jetlinks.pro.property.finance.entity.PaymentAllocationEntity;
import org.jetlinks.pro.property.finance.entity.PaymentEntity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

class OwnerPaymentRecordTest {
    @Test
    void combinedPaymentKeepsSeparateSubjectsAndRefunds() {
        var payment = new PaymentEntity();
        payment.setPaidAt("2026-12-17 21:25:00");
        payment.setStatus("PAID");
        var line = new PaymentAllocationEntity();
        line.setMethodText("现金");
        line.setSubjectName("住宅物业费");
        line.setAmount(new BigDecimal("130"));
        var property = OwnerFinanceService.paymentRecord(line, payment);

        line.setSubjectName("水费");
        line.setAmount(new BigDecimal("18.5"));
        line.setRefundedAmount(new BigDecimal("3"));
        var water = OwnerFinanceService.paymentRecord(line, payment);

        assertEquals("住宅物业费", property.subjectName());
        assertEquals("130.00", property.amount());
        assertEquals("0.00", property.refunded());
        assertEquals("水费", water.subjectName());
        assertEquals("18.50", water.amount());
        assertEquals("3.00", water.refunded());
        assertEquals(property.paidAt(), water.paidAt());
        assertEquals("现金", water.method());
    }
}
