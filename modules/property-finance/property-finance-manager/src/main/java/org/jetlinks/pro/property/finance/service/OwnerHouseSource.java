package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import lombok.RequiredArgsConstructor;

import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.property.base.archive.PropertyOwnerHouse;
import org.jetlinks.pro.property.base.command.QueryCurrentPropertyHousesCommand;
import org.jetlinks.pro.property.base.command.QueryPropertyProjectOptionsCommand;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Mono;

import java.util.List;
import java.util.stream.Collectors;

/** 跨服务只读本人房屋，并与当前应用授权项目取交集；不退回手机号或全量目录。 */
@Component
@RequiredArgsConstructor
public class OwnerHouseSource {
    private final OwnerApplicationScope applicationScope;

    public Mono<List<PropertyOwnerHouse>> rooms(String project, String space) {
        var command = new QueryCurrentPropertyHousesCommand();
        command.setProjectId(project);
        command.setSpaceId(space);
        return applicationScope
                .current()
                .then(
                        CommandSupportManagerProviders.getCommandSupport(
                                        QueryCurrentPropertyHousesCommand.SERVICE_ID)
                                .switchIfEmpty(Mono.error(error("house_source_unavailable", 503)))
                                .flatMap(support -> support.execute(command))
                                .switchIfEmpty(Mono.error(error("house_source_unavailable", 503))))
                .flatMap(this::authorizedRooms);
    }

    // projectId 是空间根节点。基础项目命令统一检查绑定组织和根节点的读取权限。
    private Mono<List<PropertyOwnerHouse>> authorizedRooms(List<PropertyOwnerHouse> rows) {
        if (rows.isEmpty()) return Mono.just(List.of());
        var roots = rows.stream()
                .map(row -> row.context().house().projectId())
                .collect(Collectors.toSet());
        return CommandSupportManagerProviders.getCommandSupport(
                        QueryPropertyProjectOptionsCommand.SERVICE_ID)
                .switchIfEmpty(Mono.error(error("project_source_unavailable", 503)))
                .flatMapMany(support -> support.execute(new QueryPropertyProjectOptionsCommand()))
                .map(PropertyProjectInfo::id)
                .filter(roots::contains)
                .collect(Collectors.toSet())
                .map(allowed -> rows.stream()
                        .filter(row -> allowed.contains(row.context().house().projectId()))
                        .toList());
    }

    public Mono<PropertyOwnerHouse> require(String project, String space) {
        if (project == null || space == null || project.length() > 64 || space.length() > 64)
            return Mono.error(error("owner_room_denied", 403));
        return rooms(project, space)
                .flatMap(
                        rooms ->
                                rooms.stream()
                                        .filter(
                                                room ->
                                                        project.equals(
                                                                        room.context()
                                                                                .house()
                                                                                .projectId())
                                                                && space.equals(
                                                                        room.context()
                                                                                .house()
                                                                                .spaceId()))
                                        .findFirst()
                                        .map(Mono::just)
                                        .orElseGet(
                                                () -> Mono.error(error("owner_room_denied", 403))));
    }
}
