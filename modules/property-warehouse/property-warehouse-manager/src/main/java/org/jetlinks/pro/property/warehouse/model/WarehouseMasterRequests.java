package org.jetlinks.pro.property.warehouse.model;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public final class WarehouseMasterRequests {
    private WarehouseMasterRequests() {
    }

    public record Input(@Size(max = 128) String projectId,
                        @NotBlank @Size(max = 128) String name,
                        Boolean enabled,
                        @Size(max = 64) String categoryId,
                        @Size(max = 64) String supplierCategory,
                        @Size(max = 128) String contact,
                        @Size(max = 64) @Pattern(regexp = "\\s*|[+()\\d\\s-]{7,24}") String telephone,
                        @Size(max = 512) String address,
                        @Size(max = 128) String managerId,
                        @PositiveOrZero @Digits(integer = 14, fraction = 6) BigDecimal area,
                        @Size(max = 128) String spec,
                        @Size(max = 32) String unit,
                        @PositiveOrZero @Digits(integer = 14, fraction = 6) BigDecimal safetyQuantity,
                        @PositiveOrZero @Digits(integer = 14, fraction = 6) BigDecimal referencePrice,
                        @Size(max = 1024) String remark,
                        @Positive Integer version,
                        Map<String, Map<String, Object>> templates) {
    }

    public record Import(@NotBlank @Size(max = 128) String projectId,
                         @NotEmpty @Size(max = 1000) List<@NotNull @Valid ImportRow> items) {
    }

    public record ImportRow(@Min(2) int row, @NotNull Input data) {
    }

    public record ImportIssue(int row, String field, String reason) {
    }

    public record ImportResult(int importedCount, List<ImportIssue> issues) {
    }
}
