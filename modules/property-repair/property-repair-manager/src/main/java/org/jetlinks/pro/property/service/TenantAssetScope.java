package org.jetlinks.pro.property.service;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import lombok.AllArgsConstructor;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.assets.AssetManager;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.tenant.assets.TenantAssetsHolder;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * 请求租户是组织/角色授权之外的强制边界，使用平台租户 AssetsHolder 与现有权限取交集。
 * 避免多组织授权或创建人权限使请求跨越当前 Cloud 项目。
 */
@Component
@AllArgsConstructor
public class TenantAssetScope {
    private final AssetManager assetManager;

    public Mono<QueryParamEntity> injectQuery(QueryParamEntity query, AssetType type, String property) {
        return PropertyPartition.current().flatMap(key -> {
            if (PropertyPartition.local(key)) {
                if ("device".equals(type.getId())) return Mono.just(query);
                return Mono.just(query.clone().toNestQuery().and("tenantId", key).getParam());
            }
            return new TenantAssetsHolder(List.of(key), assetManager).injectQuery(
                    query.clone().toNestQuery().getParam(), type.getId(), property, CrudAssetPermission.read);
        });
    }

    public Mono<Void> assertOwned(AssetType type, String id) {
        return PropertyPartition.current().flatMap(key -> {
            if (PropertyPartition.local(key)) {
                if ("business_application".equals(type.getId())) {
                    return PropertyPartition.assertApplication(key, id);
                }
                return org.jetlinks.pro.assets.AssetsHolder.assertPermission(type, id, CrudAssetPermission.read);
            }
            return new TenantAssetsHolder(List.of(key), assetManager)
                    .assertPermission0(type, List.of(id), CrudAssetPermission.read);
        });
    }
}
