package org.jetlinks.pro.property.warehouse.service;

import org.jetlinks.pro.property.warehouse.model.WarehouseKind;

import java.math.BigDecimal;

final class WarehouseRules {
    private WarehouseRules() {}

    static BigDecimal delta(WarehouseKind kind, BigDecimal quantity, BigDecimal current, BigDecimal expected) {
        return switch (kind) {
            case OUT, TRANSFER, RETURN -> quantity.negate();
            case IN, PURCHASE, RESTOCK -> quantity;
            case COUNT -> {
                if (current.compareTo(expected) != 0) throw WarehouseErrors.conflict("stale_count");
                yield quantity.subtract(expected);
            }
        };
    }

    static BigDecimal balance(BigDecimal current, BigDecimal delta) {
        BigDecimal next = current.add(delta);
        if (next.signum() < 0) throw WarehouseErrors.conflict("insufficient_stock");
        return amount(next, true);
    }

    static BigDecimal amount(BigDecimal value, boolean allowZero) {
        if (value == null) throw WarehouseErrors.invalid("invalid_quantity");
        BigDecimal canonical = value.stripTrailingZeros();
        if (canonical.signum() < 0 || !allowZero && canonical.signum() == 0
                || canonical.scale() > 6 || (long) canonical.precision() - canonical.scale() > 16) {
            throw WarehouseErrors.invalid("invalid_quantity");
        }
        return canonical.scale() < 0 ? canonical.setScale(0) : canonical;
    }

    static void checkReturn(BigDecimal original, BigDecimal returned, BigDecimal requested) {
        if (requested.add(returned).compareTo(original) > 0) {
            throw WarehouseErrors.conflict("return_exceeds_source");
        }
    }
}
