package org.jetlinks.pro.property.base.message;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import lombok.RequiredArgsConstructor;

import org.hswebframework.web.authorization.*;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.pro.assets.*;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.assets.scope.*;
import org.jetlinks.pro.authorize.BusinessApplicationDimension;
import org.jetlinks.pro.property.base.command.PropertyDirectoryCommandSupport;
import org.jetlinks.pro.property.base.entity.MessageEntry;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Mono;

import java.util.function.Supplier;

@Component
@RequiredArgsConstructor
class MessageAccess {
    private final ArchiveScope scope;
    private final PropertyDirectoryCommandSupport directory;
    private final AssetScopeResolverManager resolver;

    record Actor(
            String tenant,
            String app,
            String project,
            String user,
            String name,
            String projectName) {}

    Mono<Actor> require(String project, String resource, String action) {
        return Mono.zip(
                        PropertyPartition.current(),
                        AssetScopeContext.currentReactive()
                                .flatMap(
                                        c ->
                                                Mono.justOrEmpty(
                                                        c.getScope(
                                                                BusinessApplicationDimension
                                                                        .TYPE))),
                        scope.authenticated())
                .filter(t -> t.getT3().hasPermission(resource, action))
                .switchIfEmpty(Mono.error(new AccessDenyException()))
                .flatMap(
                        t ->
                                directory
                                        .assertProject(project)
                                        .then(scope.project(project))
                                        .flatMap(
                                                p ->
                                                        AssetsHolder.assertPermission(
                                                                        ArchiveScope.ORGANIZATION,
                                                                        p.organization().getId(),
                                                                        "query".equals(action)
                                                                                ? CrudAssetPermission
                                                                                        .read
                                                                                : CrudAssetPermission
                                                                                        .save)
                                                                .thenReturn(
                                                                        new Actor(
                                                                                t.getT1(),
                                                                                t.getT2().id(),
                                                                                project,
                                                                                t.getT3()
                                                                                        .getUser()
                                                                                        .getId(),
                                                                                t.getT3()
                                                                                        .getUser()
                                                                                        .getUsername(),
                                                                                p.root()
                                                                                        .getName()))));
    }

    /** 定时触发时重新解析原操作人的当前授权，不复用历史授权快照。 */
    <T> Mono<T> resume(MessageEntry row, Supplier<Mono<T>> work) {
        return ReactiveAuthenticationHolder.get(row.getModifierId())
                .filter(
                        a ->
                                a.getDimension(
                                                BusinessApplicationDimension.TYPE,
                                                row.getApplicationId())
                                        .filter(d -> !AssetScopeActivation.isScopeOnly(d))
                                        .isPresent())
                .flatMap(
                        a ->
                                resolver.resolve(
                                        AssetScope.of(
                                                BusinessApplicationDimension.TYPE,
                                                row.getApplicationId()),
                                        a))
                .switchIfEmpty(Mono.error(new AccessDenyException()))
                .flatMap(
                        a ->
                                AssetsHolder.fromAuth(a.authentication(), a.context())
                                        .switchIfEmpty(Mono.error(new AccessDenyException()))
                                        .flatMap(
                                                holder ->
                                                        Mono.defer(work)
                                                                .contextWrite(
                                                                        c ->
                                                                                c.put(
                                                                                                Authentication
                                                                                                        .class,
                                                                                                a
                                                                                                        .authentication())
                                                                                        .put(
                                                                                                AssetsHolder
                                                                                                        .class,
                                                                                                holder))
                                                                .contextWrite(
                                                                        AssetScopeContext.replace(
                                                                                a.context()))))
                .contextWrite(PropertyPartition.restore(row.getTenantId()));
    }
}
