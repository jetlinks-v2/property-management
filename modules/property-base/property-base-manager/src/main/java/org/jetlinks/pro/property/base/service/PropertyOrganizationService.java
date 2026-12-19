package org.jetlinks.pro.property.base.service;

import org.jetlinks.pro.assets.AssetManager;
import org.jetlinks.pro.tenant.assets.TenantAssetsHolder;
import reactor.core.publisher.Flux;
import org.jetlinks.pro.property.base.scope.PropertyPartition;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.entity.PlatformOrganization;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.*;

/** 实时查询平台组织，保留调用者的组织资产读取范围。 */
@Service
@RequiredArgsConstructor
public class PropertyOrganizationService {
    // 来自 SaaS OrganizationAssetType.type_organization；不依赖 authentication-manager 实现模块。
    static final AssetType ORGANIZATION = AssetType.of("organization");
    private final SaasOrganizationSource source;
    private final AssetManager assetManager;

    Mono<List<PlatformOrganization>> platformRows() {
        return authenticated().then(Mono.defer(source::fetchAll))
                .map(OrganizationSnapshot::from).map(rows -> List.copyOf(rows.values()));
    }

    Flux<PlatformOrganization> readable(Collection<PlatformOrganization> rows) {
        return PropertyPartition.current().flatMapMany(key -> {
            var readable = AssetsHolder.filterAssets(Flux.fromIterable(rows),
                    ORGANIZATION, PlatformOrganization::getId, CrudAssetPermission.read);
            if (PropertyPartition.local(key)) return readable;
            return new TenantAssetsHolder(List.of(key), assetManager).filter(
                    readable, ORGANIZATION, PlatformOrganization::getId, false, CrudAssetPermission.read);
        });
    }

    Mono<List<PlatformOrganization>> visible() {
        return platformRows().flatMapMany(this::readable).collectList();
    }

    public Mono<List<PlatformOrganization>> tree() {
        return visible().map(this::toTree);
    }

    public Mono<PlatformOrganization> detail(String id) {
        return authenticated()
                .then(AssetsHolder.assertPermission(ORGANIZATION, id, CrudAssetPermission.read))
                .then(visible())
                .flatMapIterable(rows -> rows).filter(row -> row.getId().equals(id)).next()
                .switchIfEmpty(Mono.error(new BusinessException.NoStackTrace("error.property_org_not_found", 404)));
    }

    private Mono<Authentication> authenticated() {
        // 平台管理员可以没有普通 Holder，空 Holder 由框架解释为不受限；匿名仍必须拒绝。
        return PropertyPartition.authenticated();
    }

    private List<PlatformOrganization> toTree(List<PlatformOrganization> entities) {
        entities.sort(
                Comparator.comparing(
                                PlatformOrganization::getSortIndex,
                                Comparator.nullsLast(Long::compareTo))
                        .thenComparing(PlatformOrganization::getId));
        var byId = new LinkedHashMap<String, PlatformOrganization>();
        entities.forEach(
                entity -> {
                    entity.setChildren(new ArrayList<>());
                    byId.put(entity.getId(), entity);
                });
        var roots = new ArrayList<PlatformOrganization>();
        entities.forEach(
                entity -> {
                    var parent = byId.get(entity.getParentId());
                    // 父级不可见时，直接作为可见根节点展示，不查询或补出越权父级名称。
                    if (parent == null) roots.add(entity);
                    else parent.getChildren().add(entity);
                });
        return roots;
    }
}
