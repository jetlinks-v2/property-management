package org.jetlinks.pro.property.finance.parking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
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

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
            .withResolverStyle(ResolverStyle.STRICT);

    public static long minutes(String enteredAt, String exitedAt) {
        if (enteredAt == null || exitedAt == null) throw new IllegalArgumentException();
        var start = LocalDateTime.parse(enteredAt, TIME);
        var end = LocalDateTime.parse(exitedAt, TIME);
        if (start.getYear() < 1900 || end.getYear() > 9900 || !end.isAfter(start))
            throw new IllegalArgumentException();
        return Duration.between(start, end).toMinutes();
    }

    public static LocalDate monthlyEnd(LocalDate start, Integer months) {
        if (months == null || months < 1 || months > 60) throw new IllegalArgumentException();
        return start.plusMonths(months).minusDays(1);
    }

    public static BigDecimal amount(Kind kind, BigDecimal unit, Integer months, Long minutes) {
        if (kind == Kind.WHITELIST) return BigDecimal.ZERO.setScale(2);
        if (unit == null || unit.signum() <= 0 || unit.compareTo(new BigDecimal("99999999")) > 0
                || unit.stripTrailingZeros().scale() > 2) throw new IllegalArgumentException();
        if (kind == Kind.TEMPORARY) {
            if (minutes == null || minutes <= 0) throw new IllegalArgumentException();
            // 先乘分钟数，最后折算小时并舍入到分，避免中间时长舍入产生分差。
            return unit.multiply(BigDecimal.valueOf(minutes)).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
        }
        if (kind == Kind.OWNED) return unit.setScale(2);
        if (months == null || months < 1 || months > 60) throw new IllegalArgumentException();
        return unit.multiply(BigDecimal.valueOf(months)).setScale(2);
    }
}
