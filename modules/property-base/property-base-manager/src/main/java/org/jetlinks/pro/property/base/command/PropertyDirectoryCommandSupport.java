package org.jetlinks.pro.property.base.command;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.jetlinks.core.annotation.command.CommandHandler;
import org.jetlinks.pro.annotation.command.CommandService;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.entity.PropertyUserEntity;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.jetlinks.pro.property.base.service.PropertyUserScope;
import org.jetlinks.pro.property.base.space.PropertySpaceInfo;
import org.jetlinks.pro.property.base.user.PropertyUserInfo;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.util.List;

/** 报修等消费方的只读边界：员工从平台人员读取，按调用者资产与当前租户/应用范围取交集。 */
@Component @Authorize @RequiredArgsConstructor
@CommandService(id = QueryPropertyUsersCommand.SERVICE_ID, name = "物业基础目录", description = "项目、身份与空间归属的只读公共契约")
public class PropertyDirectoryCommandSupport {
    private final ReactiveRepository<PropertyUserEntity, String> users;
    private final ArchiveScope archive;
    private final PropertyUserScope userScope;
    private final PropertyEmployeeCommandSupport employees;

    @CommandHandler(name = "查询物业项目")
    public Flux<PropertyOrganizationInfo> projects(QueryPropertyProjectsCommand command) {
        return archive.projects().flatMapMany(Flux::fromIterable)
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
        return archive.project(projectId).then();
    }

    @CommandHandler(name = "查询物业用户身份")
    public Flux<PropertyUserInfo> users(QueryPropertyUsersCommand command) {
        if (command.getIds() == null || command.getIds().size() > 20_000)
            return Flux.error(ArchiveScope.error("too_many", 400));
        if (command.isEmployeesOnly()) {
            var accounts = command.getAccountIds();
            if (accounts != null && accounts.isEmpty()) return Flux.empty();
            if (accounts != null && accounts.size() > 20_000) return Flux.error(ArchiveScope.error("too_many", 400));
            return PropertyPartition.current().thenMany(employees.candidates(command.getProjectId(), command.getIds()))
                    .filter(row -> accounts == null || !java.util.Collections.disjoint(accounts, row.userIds()))
                    .map(row -> {
                        var info = new PropertyUserInfo();
                        info.setId(row.id());
                        info.setUserIds(accounts == null ? row.userIds() : row.userIds().stream().filter(accounts::contains).toList());
                        info.setName(row.name());
                        info.setTelephone(row.telephone());
                        info.setUsername(row.username());
                        info.setStatus((byte) 1);
                        info.setIdentities(List.of("employee"));
                        return info;
                    });
        }
        var query = QueryParamEntity.newQuery().where("deleted", false)
            .when(!command.getIds().isEmpty(), q -> q.in("id", command.getIds()))
            .orderByAsc("id").noPaging().getParam();
        return userScope.query(query, command.getProjectId())
            .flatMapMany(q -> users.createQuery().setParam(q).fetch())
            .take(20_001).collectList().flatMapMany(rows -> {
                if (rows.size() > 20_000) return Flux.error(ArchiveScope.error("too_many", 400));
                return Flux.fromIterable(rows).map(row -> {
                    var info = new PropertyUserInfo(); info.setId(row.getId()); info.setName(row.getName());
                    info.setUsername(row.getUsername()); info.setTelephone(row.getTelephone()); info.setStatus(row.getStatus());
                    return info;
                });
            });
    }

    @CommandHandler(name = "查询项目空间")
    public Flux<PropertySpaceInfo> spaces(QueryPropertySpacesCommand command) {
        return archive.project(command.getProjectId()).flatMapMany(project ->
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
