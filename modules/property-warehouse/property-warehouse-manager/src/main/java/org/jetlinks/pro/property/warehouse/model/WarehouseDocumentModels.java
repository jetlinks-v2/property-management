package org.jetlinks.pro.property.warehouse.model;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentLineEntity;

import java.math.BigDecimal;
import java.util.List;

public final class WarehouseDocumentModels {
    private WarehouseDocumentModels() {}

    public record LineInput(@NotBlank @Size(max = 64) String materialId,
                            @NotNull BigDecimal quantity, BigDecimal unitPrice) {}

    public record Create(@NotBlank @Size(max = 64) String projectId,
                         @Size(max = 64) String warehouseId,
                         @Size(max = 64) String targetWarehouseId,
                         @Size(max = 64) String supplierId,
                         @Size(max = 64) String handlerId,
                         @Size(max = 64) String sourceDocumentId,
                         @Size(max = 500) String remark,
                         @Size(max = 200) List<@NotNull @Valid LineInput> lines,
                         @Size(max = 36) String clientRequestId,
                         @Size(max = 64) String departmentId,
                         @Size(max = 64) String recipientId,
                         @Size(max = 64) String applicantId,
                         @Size(max = 10) String businessDate) {}

    public record Complete(@NotNull Integer version, @Size(max = 64) String warehouseId,
                           @Size(max = 64) String handlerId,
                           @Size(max = 200) List<@NotNull @Valid LineInput> lines) {}

    public record Reject(@NotNull Integer version, @NotBlank @Size(max = 500) String remark) {}

    public record Detail(@JsonUnwrapped WarehouseDocumentEntity document,
                         List<WarehouseDocumentLineEntity> lines) {}
}
