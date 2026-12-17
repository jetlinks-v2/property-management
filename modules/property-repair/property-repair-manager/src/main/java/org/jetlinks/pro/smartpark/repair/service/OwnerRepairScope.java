package org.jetlinks.pro.smartpark.repair.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.authorize.BusinessApplicationDimension;
import org.jetlinks.pro.property.base.archive.PropertyHouseInfo;
import org.jetlinks.pro.property.base.command.QueryCurrentPropertyHousesCommand;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** 每次读取和写入都重新校验应用成员、项目及本人有效房屋关系。 */
@Component
@RequiredArgsConstructor
public class OwnerRepairScope {
    private final RepairContextProvider contexts;
    private final RepairDirectory directory;

    record Room(RepairContext context, PropertyOrganizationInfo project, PropertyHouseInfo house) {
        QueryParamEntity query() {
            return QueryParamEntity.newQuery().where("tenantId", context.tenantId())
                .and("applicationId", context.applicationId()).and("businessProjectId", project.getId())
                .and("spaceId", house.spaceId()).and("reporterId", context.userId())
                .and("reportSource", 2).and("intakeIdentity", "owner").getParam();
        }
    }

    Mono<Room> require(String project, String space) {
        var command = new QueryCurrentPropertyHousesCommand();
        command.setProjectId(project);
        command.setSpaceId(space);
        return contexts.current()
            .filterWhen(ctx -> Authentication.currentReactive().map(auth ->
                auth.getDimensions(BusinessApplicationDimension.TYPE).stream()
                    .anyMatch(d -> ctx.applicationId().equals(d.getId()))))
            .flatMap(ctx -> directory.support(QueryCurrentPropertyHousesCommand.SERVICE_ID)
                .flatMap(s -> s.execute(command))
                .flatMapIterable(rows -> rows)
                .map(row -> row.context().house())
                .filter(h -> project.equals(h.projectId()) && space.equals(h.spaceId()))
                .next()
                .flatMap(house -> directory.project(project).map(p -> new Room(ctx, p, house))))
            .switchIfEmpty(Mono.error(new AccessDenyException()));
    }
}
