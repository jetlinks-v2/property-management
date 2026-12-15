package org.jetlinks.pro.property.finance.parking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;

public final class ParkingRules {
    private ParkingRules() {}

    public enum Kind { MONTHLY, OWNED, WHITELIST, TEMPORARY }

    public static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai"));
    }

    public static String plate(String value) {
        var plate = value == null ? "" : value.toUpperCase(Locale.ROOT).replaceAll("[·\\s-]", "");
        if (!plate.matches("[\\p{IsHan}A-Z0-9]{5,16}")) throw new IllegalArgumentException();
        return plate;
    }

    public static LocalDate end(Kind kind, LocalDate start, Integer months) {
        if (kind == Kind.TEMPORARY) return start;
        if (kind != Kind.MONTHLY) return null;
        if (months == null || months < 1 || months > 60) throw new IllegalArgumentException();
        return start.plusMonths(months).minusDays(1);
    }

    public static BigDecimal amount(Kind kind, BigDecimal unit, Integer months) {
        if (kind == Kind.WHITELIST) return BigDecimal.ZERO.setScale(2);
        if (unit == null || unit.signum() <= 0 || unit.compareTo(new BigDecimal("99999999")) > 0
                || unit.stripTrailingZeros().scale() > 2) throw new IllegalArgumentException();
        if (kind == Kind.MONTHLY && (months == null || months < 1 || months > 60))
            throw new IllegalArgumentException();
        return unit.multiply(BigDecimal.valueOf(kind == Kind.MONTHLY ? months : 1))
                .setScale(2, RoundingMode.UNNECESSARY);
    }
}
