package org.jetlinks.pro.patrol.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.exception.BusinessException;
import org.hswebframework.web.exception.NotFoundException;
import org.jetlinks.core.command.CommandSupport;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.patrol.entity.PatrolExecutionEntity;
import org.jetlinks.pro.patrol.integration.PatrolScope;
import org.jetlinks.pro.smartpark.repair.api.CreatePatrolRepairCommand;
import org.jetlinks.pro.smartpark.repair.api.GetPatrolRepairCommand;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairOptions;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairRequest;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairTicket;
import org.jetlinks.pro.smartpark.repair.api.QueryPatrolRepairOptionsCommand;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class PatrolRepairBridge {
    private final PatrolAnomalyService anomalies;
    private final PatrolExecutionService executions;
    private final PatrolScope scope;

    @Value("${property.patrol.repair-application-id:}")
    private String repairApplicationId;

    public Mono<PatrolRepairOptions> options(String id) {
        return target().flatMap(app -> support().flatMap(service ->
                service.execute(new QueryPatrolRepairOptionsCommand().forAnomaly(id, app))));
    }

    public Mono<PatrolRepairTicket> transfer(String id, PatrolRepairRequest request) {
        return anomalies.find(id).flatMap(row -> Mono.justOrEmpty(row.getRepairApplicationId())
                .switchIfEmpty(target()).flatMap(app -> support().flatMap(service ->
                        service.execute(new CreatePatrolRepairCommand().forAnomaly(id, app, request))))
                .flatMap(ticket -> persist(id, ticket)));
    }

    public Mono<PatrolRepairTicket> linked(String id) {
        return anomalies.find(id).flatMap(row -> Mono.justOrEmpty(row.getRepairApplicationId()))
                .switchIfEmpty(Mono.error(NotFoundException::new))
                .flatMap(app -> support().flatMap(service -> service.execute(new GetPatrolRepairCommand().forAnomaly(id, app))));
    }

    private Mono<PatrolRepairTicket> persist(String id, PatrolRepairTicket ticket) {
        return executions.createUpdate().set(PatrolExecutionEntity::getRepairOrderId, ticket.id())
                .set(PatrolExecutionEntity::getRepairOrderNumber, ticket.number())
                .set(PatrolExecutionEntity::getRepairApplicationId, ticket.applicationId())
                .where(PatrolExecutionEntity::getId, id).execute().thenReturn(ticket);
    }

    private Mono<String> target() {
        return repairApplicationId.isBlank() ? scope.current().map(PatrolScope.Current::applicationId)
                : Mono.just(repairApplicationId.trim());
    }

    private Mono<CommandSupport> support() {
        return CommandSupportManagerProviders.getCommandSupport(CreatePatrolRepairCommand.SERVICE_ID)
                .switchIfEmpty(Mono.error(new BusinessException("error.patrol.repair_unavailable", 503)));
    }
}
