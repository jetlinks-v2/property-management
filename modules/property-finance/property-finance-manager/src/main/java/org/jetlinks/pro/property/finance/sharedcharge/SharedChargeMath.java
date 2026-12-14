package org.jetlinks.pro.property.finance.sharedcharge;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class SharedChargeMath {
    private SharedChargeMath() {}

    public record Weight(String spaceId, BigDecimal buildingArea) {}
    private record Portion(int index, String spaceId, BigInteger remainder) {}

    public static BigDecimal positive(String value, int scale) {
        if (value == null || !value.matches("[0-9]{1,18}(\\.[0-9]{1," + scale + "})?"))
            throw error("shared_amount", 400);
        return positive(new BigDecimal(value));
    }

    public static BigDecimal positive(BigDecimal value) {
        if (value == null || value.signum() <= 0) throw error("shared_amount", 400);
        return value;
    }

    public static BigDecimal money(BigDecimal amount) {
        var rounded = amount.setScale(2, RoundingMode.HALF_UP);
        if (rounded.precision() > 20 || rounded.signum() <= 0) throw error("shared_amount", 400);
        return rounded;
    }

    /** Each exact remainder uses the same denominator. Add leftover cents in descending remainder order. */
    public static List<BigDecimal> divide(BigDecimal amount, List<Weight> weights) {
        if (weights.isEmpty()) throw error("shared_input", 400);
        var total = money(amount).movePointRight(2).toBigIntegerExact();
        var areas = weights.stream().map(weight -> {
            var area = weight.buildingArea();
            if (area == null || area.signum() <= 0 || area.stripTrailingZeros().scale() > 2)
                throw error("shared_area", 409);
            return area.movePointRight(2).toBigIntegerExact();
        }).toList();
        var denominator = areas.stream().reduce(BigInteger.ZERO, BigInteger::add);
        var amounts = new ArrayList<BigDecimal>(areas.size());
        var portions = new ArrayList<Portion>(areas.size());
        var allocated = BigInteger.ZERO;
        for (int i = 0; i < weights.size(); i++) {
            var share = total.multiply(areas.get(i)).divideAndRemainder(denominator);
            amounts.add(new BigDecimal(share[0], 2));
            portions.add(new Portion(i, weights.get(i).spaceId(), share[1]));
            allocated = allocated.add(share[0]);
        }
        portions.sort(Comparator.comparing(Portion::remainder).reversed().thenComparing(Portion::spaceId));
        int remainder = total.subtract(allocated).intValueExact();
        for (int i = 0; i < remainder; i++) {
            int index = portions.get(i).index();
            amounts.set(index, amounts.get(index).add(new BigDecimal("0.01")));
        }
        return amounts;
    }
}
