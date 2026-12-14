package org.jetlinks.pro.property.finance.sharedcharge;

import java.time.LocalDate;
import java.util.List;

public record SharedChargeInput(
        String standardId, LocalDate periodStart, LocalDate periodEnd,
        LocalDate receivableDate, LocalDate dueDate, String totalAmount, String usage,
        List<House> houses, String requestId, String fingerprint) {
    public record House(String spaceId, String relationshipId) {}
}
