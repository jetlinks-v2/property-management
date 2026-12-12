package org.jetlinks.pro.property.base.command;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.core.annotation.command.CommandHandler;
import org.jetlinks.pro.annotation.command.CommandService;
import org.jetlinks.pro.assets.AssetManager;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.jetlinks.pro.property.base.entity.PropertyUserEntity;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.jetlinks.pro.property.base.service.PropertyUserScope;
import org.jetlinks.pro.property.base.space.PropertySpaceInfo;
import org.jetlinks.pro.property.base.user.PropertyUserInfo;
import org.jetlinks.pro.tenant.assets.TenantAssetsHolder;
import org.jetlinks.pro.tenant.holder.TenantHolder;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.util.List;

/** 报修等消费方的只读边界：基础标注只从 pm 表读取，按调用者资产与当前租户/应用范围取交集。 */
@Component @Authorize @RequiredArgsConstructor
@CommandService(id = QueryPropertyUsersCommand.SERVICE_ID, name = "物业基础目录", description = "项目、身份与空间归属的只读公共契约")
public class PropertyDirectoryCommandSupport {
    private final ReactiveRepository<PropertyUserEntity, String> users;
    private final ArchiveScope archive;
    private final AssetManager assetManager;
    private final PropertyUserScope userScope;

    @CommandHandler(name = "查询物业项目")
    public Flux<PropertyOrganizationInfo> projects(QueryPropertyProjectsCommand command) {
        return tenantAssets().flatMapMany(tenant -> tenant.filter(
                        archive.projects().flatMapMany(Flux::fromIterable),
                        ArchiveScope.ORGANIZATION, ArchiveScope.ProjectOption::organizationId,
                        false, CrudAssetPermission.read))
                .map(project -> {
                    var info = new PropertyOrganizationInfo();
                    info.setId(project.id());
                    info.setName(project.name());
                    info.setOrganizationId(project.organizationId());
                    info.setChildren(List.of());
                    return info;
                });
    }

    public Mono<Void> assertProject(String projectId) {
        return tenantProject(projectId).then();
    }

    private Mono<ArchiveScope.Project> tenantProject(String projectId) {
        return tenantAssets().flatMap(tenant -> tenant.filter(
                        archive.project(projectId).flux(), ArchiveScope.ORGANIZATION,
                        project -> project.organization().getId(), false, CrudAssetPermission.read)
                .next().switchIfEmpty(Mono.error(new AccessDenyException())));
    }

    private Mono<TenantAssetsHolder> tenantAssets() {
        return TenantHolder.currentId().switchIfEmpty(Mono.error(new AccessDenyException()))
                .map(tenant -> new TenantAssetsHolder(List.of(tenant), assetManager));
    }

    @CommandHandler(name = "查询物业用户身份")
    public Flux<PropertyUserInfo> users(QueryPropertyUsersCommand command) {
        if (command.getIds() == null || command.getIds().size() > 20_000)
            return Flux.error(ArchiveScope.error("too_many", 400));
        var query = QueryParamEntity.newQuery().where("deleted", false)
            .when(!command.getIds().isEmpty(), q -> q.in("id", command.getIds()))
            .when(command.isEmployeesOnly(), q -> q.and("employee", true).and("status", 1))
            .orderByAsc("id").noPaging().getParam();
        return Flux.deferContextual(context -> {
                String tenant = TenantHolder.readTenantId(context);
                if (tenant == null && !AssetScopeContext.current(context).contains("business_application"))
                    return Flux.error(new AccessDenyException());
                // 应用入口没有显式租户；userScope 仍由平台 Holder 校验应用 Scope 与原 user 权限。
                // 显式选择了租户时继续叠加租户边界，不从应用 ID 或操作者推断租户。
                return userScope.query(query, command.getProjectId()).flatMapMany(q -> {
                    var readable = users.createQuery().setParam(q).fetch();
                    return tenant == null ? readable : new TenantAssetsHolder(List.of(tenant), assetManager)
                        .filter(readable, AssetType.of("user"), PropertyUserEntity::getId,
                            false, CrudAssetPermission.read);
                });
            })
            .take(20_001).collectList().flatMapMany(rows -> {
                if (rows.size() > 20_000) return Flux.error(ArchiveScope.error("too_many", 400));
                return Flux.fromIterable(rows).map(row -> {
                    var info = new PropertyUserInfo(); info.setId(row.getId()); info.setName(row.getName());
                    info.setUsername(row.getUsername()); info.setTelephone(row.getTelephone()); info.setStatus(row.getStatus());
                    info.setIdentities(row.getIdentities().stream().map(identity -> identity.getValue()).toList());
                    return info;
                });
            });
    }

    @CommandHandler(name = "查询项目空间")
    public Flux<PropertySpaceInfo> spaces(QueryPropertySpacesCommand command) {
        return tenantProject(command.getProjectId()).flatMapMany(project ->
                archive.spaces(project, null, CrudAssetPermission.read).flatMapMany(Flux::fromIterable)
                        .map(row -> {
                            var info = new PropertySpaceInfo();
                            info.setId(row.getId());
                            info.setName(row.getName());
                            info.setParentId(row.getParentId());
                            info.setRootId(row.getRootId());
                            info.setOrganizationId(project.organization().getId());
                            info.setFullName(row.getFullName());
                            info.setLeaf(row.getLeaf());
                            return info;
                        }));
    }
}
