package org.jetlinks.pro.smartpark.repair.service;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.ReactiveAuthenticationHolder;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.core.annotation.command.CommandHandler;
import org.jetlinks.pro.annotation.command.CommandService;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.jetlinks.pro.assets.scope.AssetScopeResolverManager;
import org.jetlinks.pro.authorize.BusinessApplicationDimension;
import org.jetlinks.pro.property.service.TenantAssetScope;
import org.jetlinks.pro.smartpark.repair.api.CreatePatrolRepairCommand;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairRequest;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairSource;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairTicket;
import org.jetlinks.pro.smartpark.repair.entity.PatrolRepairLinkEntity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Supplier;

@Component
@Authorize
@RequiredArgsConstructor
@CommandService(id = CreatePatrolRepairCommand.SERVICE_ID, name = "巡更异常转报事")
public class PatrolRepairCommandSupport {
    private final ObjectProvider<PatrolRepairSource> source;
    private final AssetScopeResolverManager resolver;
    private final TenantAssetScope tenantScope;
    private final PatrolRepairLinks links;
    private final PatrolRepairTransaction transaction;
    private final RepairOrderManager orders;

    @CommandHandler(name = "巡更异常生成报事工单")
    public Mono<PatrolRepairTicket> create(CreatePatrolRepairCommand command) {
        return authorize(command.getExecutionId(), true).flatMap(origin ->
            withTarget(command.getTargetApplicationId(), "create", () ->
                links.findById(origin.key()).flatMap(link -> read(link, command.getTargetApplicationId()))
                    .switchIfEmpty(Mono.defer(() -> create(origin, command.getTargetApplicationId(), command.getRequest()))
                        .onErrorResume(DuplicateKeyException.class, error ->
                            links.findById(origin.key()).flatMap(link -> read(link, command.getTargetApplicationId()))
                                 .switchIfEmpty(Mono.error(error))))));
    }

    @CommandHandler(name = "查询巡更关联报事")
    public Mono<PatrolRepairTicket> get(org.jetlinks.pro.smartpark.repair.api.GetPatrolRepairCommand command) {
        return authorize(command.getExecutionId(), false).flatMap(origin ->
            withTarget(command.getTargetApplicationId(), "query", () -> links.findById(origin.key())
                .switchIfEmpty(Mono.error(org.hswebframework.web.exception.NotFoundException::new))
                .flatMap(link -> read(link, command.getTargetApplicationId()))));
    }

    @CommandHandler(name = "查询巡更转报事选项")
    public Mono<org.jetlinks.pro.smartpark.repair.api.PatrolRepairOptions> options(
            org.jetlinks.pro.smartpark.repair.api.QueryPatrolRepairOptionsCommand command) {
        return authorize(command.getExecutionId(), true).flatMap(origin ->
            withTarget(command.getTargetApplicationId(), "create", () -> transaction.options(origin.anomaly().projectId())));
    }

    private Mono<PatrolRepairTicket> create(Origin origin, String target, PatrolRepairRequest request) {
        var link = new PatrolRepairLinkEntity();
        link.setId(origin.key());
        link.setTargetApplicationId(target);
        link.setNote(request.note());
        return transaction.create(link, origin.anomaly(), request);
    }

    private Mono<PatrolRepairTicket> read(PatrolRepairLinkEntity link, String target) {
        if (!target.equals(link.getTargetApplicationId())) return Mono.error(new AccessDenyException());
        return orders.read(link.getOrderId()).map(order -> PatrolRepairTransaction.ticket(order, link.getNote()));
    }

    private Mono<Origin> authorize(String executionId, boolean transfer) {
        return Mono.defer(() -> {
            var verifier = source.getIfAvailable();
            if (verifier == null) return Mono.error(new AccessDenyException());
            return Mono.zip(PropertyPartition.current(),
                AssetScopeContext.currentReactive().flatMap(scope -> Mono.justOrEmpty(scope.getScope(BusinessApplicationDimension.TYPE))),
                verifier.authorize(executionId, transfer))
                .map(tuple -> {
                    String key = tuple.getT1() + ":" + tuple.getT2().id() + ":" + executionId;
                    return new Origin(UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString(), tuple.getT3());
                }).switchIfEmpty(Mono.error(new AccessDenyException()));
        });
    }

    private <T> Mono<T> withTarget(String target, String action, Supplier<Mono<T>> work) {
        return Authentication.currentReactive()
            .flatMap(auth -> tenantScope.assertOwned(AssetType.of("business_application"), target)
                .then(ReactiveAuthenticationHolder.get(auth.getUser().getId()))
                .flatMap(current -> QualityRepairCommandSupport.activateTarget(resolver, current, target)))
            .filter(active -> active.authentication().hasPermission("repair-order", action))
            .switchIfEmpty(Mono.error(new AccessDenyException()))
            .flatMap(active -> AssetsHolder.fromAuth(active.authentication(), active.context())
                .flatMap(holder -> Mono.defer(work)
                    .contextWrite(context -> context.put(Authentication.class, active.authentication()).put(AssetsHolder.class, holder))
                    .contextWrite(AssetScopeContext.replace(active.context()))));
    }

    private record Origin(String key, PatrolRepairSource.Anomaly anomaly) {}
}
