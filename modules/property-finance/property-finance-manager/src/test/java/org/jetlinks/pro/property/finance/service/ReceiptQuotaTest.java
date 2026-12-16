package org.jetlinks.pro.property.finance.service;

import org.jetlinks.pro.property.finance.entity.PaymentAllocationEntity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReceiptQuotaTest {
    private static PaymentAllocationEntity payment(String method, int amount, int refunded, int pending) {
        var line = new PaymentAllocationEntity();
        line.setMethod(method);
        line.setAmount(BigDecimal.valueOf(amount));
        line.setRefundedAmount(BigDecimal.valueOf(refunded));
        line.setRefundReservedAmount(BigDecimal.valueOf(pending));
        return line;
    }

    private static DocumentSourceService.Source bill(PaymentAllocationEntity... lines) {
        return new DocumentSourceService.Source(null, null, null, null, null, null, null,
                null, null, null, null, null, null, new BigDecimal("200.00"),
                new BigDecimal("200.00"), new BigDecimal("60.00"), new BigDecimal("140.00"),
                null, null, List.of(lines), null, null);
    }

    @Test
    void receiptOnlyUsesPaidPartAndKeepsInvoiceRule() {
        var source = bill(payment("1", 120, 20, 10), payment("ADVANCE", 50, 0, 0),
                payment("DEPOSIT", 50, 0, 0));
        assertEquals("30.00", source.availableFor("RECEIPT").toPlainString());
        assertEquals("140.00", source.availableFor("INVOICE").toPlainString());
        assertEquals("0.00", bill().availableFor("RECEIPT").toPlainString());
        assertEquals("0.00", bill(payment("2", 50, 50, 0)).availableFor("RECEIPT").toPlainString());
        assertEquals("140.00", bill(payment("3", 250, 0, 0)).availableFor("RECEIPT").toPlainString());
    }
}
