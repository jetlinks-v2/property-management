package org.jetlinks.pro.smartpark.repair.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.jetlinks.core.command.AbstractCommand;
import reactor.core.publisher.Mono;

public class CreatePatrolRepairCommand extends AbstractCommand<Mono<PatrolRepairTicket>, CreatePatrolRepairCommand> {
    public static final String SERVICE_ID = "propertyRepair:patrol";

    @NotBlank
    public String getExecutionId() {
        return getOrNull("executionId", String.class);
    }

    @NotBlank
    public String getTargetApplicationId() {
        return getOrNull("targetApplicationId", String.class);
    }

    @Valid
    @NotNull
    public PatrolRepairRequest getRequest() {
        return getOrNull("request", PatrolRepairRequest.class);
    }

    public CreatePatrolRepairCommand forAnomaly(String id, String target, PatrolRepairRequest request) {
        return with("executionId", id).with("targetApplicationId", target).with("request", request);
    }
}
