package org.jetlinks.pro.smartpark.repair.api;

import jakarta.validation.constraints.NotBlank;
import org.jetlinks.core.command.AbstractCommand;
import reactor.core.publisher.Mono;

public class GetPatrolRepairCommand extends AbstractCommand<Mono<PatrolRepairTicket>, GetPatrolRepairCommand> {
    @NotBlank
    public String getExecutionId() {
        return getOrNull("executionId", String.class);
    }

    @NotBlank
    public String getTargetApplicationId() {
        return getOrNull("targetApplicationId", String.class);
    }

    public GetPatrolRepairCommand forAnomaly(String id, String target) {
        return with("executionId", id).with("targetApplicationId", target);
    }
}
