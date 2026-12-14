package org.jetlinks.pro.property.finance.service;

import lombok.RequiredArgsConstructor;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.message.PropertyArrearsSource;
import org.jetlinks.pro.property.finance.entity.ReceivableEntity;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;

@Component
@RequiredArgsConstructor
public class MessageArrearsSource implements PropertyArrearsSource {
    private final FinanceScope scope;
    private final ReactiveRepository<ReceivableEntity, String> bills;

    public Flux<Bill> outstanding(String projectId) {
        return scope.authenticated()
                .filter(auth -> auth.hasPermission("property-finance-receivable", "query"))
                .switchIfEmpty(Mono.error(new AccessDenyException()))
                .then(scope.project(projectId, CrudAssetPermission.read))
                .thenMany(
                        Flux.defer(
                                () ->
                                        AssetsHolder.filterAssets(
                                                bills.createQuery()
                                                        .where("projectId", projectId)
                                                        .and("deleted", false)
                                                        .gt("arrears", BigDecimal.ZERO)
                                                        .fetch(),
                                                AssetType.of("space"),
                                                ReceivableEntity::getSpaceId,
                                                CrudAssetPermission.read)))
                .map(
                        b ->
                                new Bill(
                                        b.getCustomerId(),
                                        b.getSpaceId(),
                                        b.getCustomerRelationshipId(),
                                        b.getAccountPeriod(),
                                        b.getDueDate(),
                                        b.getArrears(),
                                        b.getSubjectName()));
    }
}
