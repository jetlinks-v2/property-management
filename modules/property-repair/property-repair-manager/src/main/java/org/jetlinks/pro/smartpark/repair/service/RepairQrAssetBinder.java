package org.jetlinks.pro.smartpark.repair.service;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import lombok.AllArgsConstructor;
import org.jetlinks.pro.assets.AssetBindManager;
import org.jetlinks.pro.assets.AssetBindRequest;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.util.List;

/** 服务端能力创建的资产绑定到已验证的真实租户、应用、项目组织，不绑定虚构的匿名员工。 */
@Component @AllArgsConstructor
public class RepairQrAssetBinder {
    private final AssetBindManager bindings;
    Mono<Void> bind(String assetType,String assetId,RepairQrGrantProvider.Grant grant) {
        return bind(assetType,assetId,grant.context(),grant.project.getId());
    }
    Mono<Void> bind(String assetType,String assetId,RepairContext ctx,String organizationId) {
        var targets = Flux.just(
            request("business_application",ctx.applicationId(),assetType,assetId),
            request("org",organizationId,assetType,assetId));
        if (!PropertyPartition.local(ctx.tenantId())) {
            targets = targets.startWith(request("tenant",ctx.tenantId(),assetType,assetId));
        }
        return bindings.bindAssets(targets);
    }
    private AssetBindRequest request(String type,String target,String assetType,String id) {
        return new AssetBindRequest(type,target,assetType,List.of(id),List.of(),true,null);
    }
}
