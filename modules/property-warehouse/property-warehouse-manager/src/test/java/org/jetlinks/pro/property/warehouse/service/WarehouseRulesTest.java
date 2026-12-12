package org.jetlinks.pro.property.warehouse.service;

import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.warehouse.model.WarehouseKind;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class WarehouseRulesTest {
    @Test
    void derivesInboundOutboundAndCountDeltas() {
        assertEquals(new BigDecimal("4"), WarehouseRules.delta(WarehouseKind.PURCHASE, n("4"), n("2"), null));
        assertEquals(new BigDecimal("-4"), WarehouseRules.delta(WarehouseKind.RETURN, n("4"), n("5"), null));
        assertEquals(0, n("-2").compareTo(
                WarehouseRules.delta(WarehouseKind.COUNT, n("3"), n("5"), n("5.00"))));
    }

    @Test
    void insufficientStockAndStaleCountAreConflicts() {
        assertThrows(BusinessException.class, () -> WarehouseRules.balance(n("1"), n("-2")));
        assertThrows(BusinessException.class, () -> WarehouseRules.delta(WarehouseKind.COUNT, n("3"), n("5"), n("4")));
    }

    @Test
    void returnQuantityIncludesPreviousReturnsAndMayNotExceedSource() {
        assertDoesNotThrow(() -> WarehouseRules.checkReturn(n("8"), n("3"), n("5")));
        assertThrows(BusinessException.class, () -> WarehouseRules.checkReturn(n("8"), n("4"), n("5")));
    }

    private static BigDecimal n(String value) {
        return new BigDecimal(value);
    }
}
