package org.jetlinks.pro.property.base.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.Dimension;
import org.jetlinks.pro.assets.AssetBindManager;
import org.jetlinks.pro.assets.impl.supports.OrgAssetsAccessSupport;
import org.jetlinks.pro.authorize.OrgDimensionType;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

/** 使用平台认证提供的在职人员和直属组织维度，不要求员工拥有人员档案查询权限。 */
@Component
@RequiredArgsConstructor
public class SaasProjectSource {
    private final AssetBindManager assets;

    public record Link(String organizationId, String spaceId) {}

    Mono<Set<String>> memberships(Authentication auth) {
        if (auth.getDimensions("person").stream().noneMatch(d -> validId(d.getId()))) {
            return Mono.just(Set.of());
        }
        // org 包含继承的下级组织，只有平台明确标为直属的组织才参与匹配。
        return Mono.just(auth.getDimensions(OrgDimensionType.org.getId()).stream()
                .filter(org -> org.getOption(OrgAssetsAccessSupport.IS_DIRECT)
                        .map(value -> Boolean.TRUE.equals(value) || "true".equals(value))
                        .orElse(false))
                .map(Dimension::getId)
                .filter(SaasProjectSource::validId)
                .collect(Collectors.toUnmodifiableSet()));
    }

    private static boolean validId(String id) {
        return id != null && !id.isBlank();
    }

    public Flux<Link> links(Collection<String> spaceIds) {
        if (spaceIds.isEmpty()) return Flux.empty();
        return assets.getBindings(OrgDimensionType.org, ArchiveScope.SPACE, spaceIds)
                .filter(binding -> OrgDimensionType.org.isSameType(binding.getTargetType()))
                .map(binding -> new Link(binding.getTargetId(), binding.getAssetId()))
                .distinct();
    }
}
