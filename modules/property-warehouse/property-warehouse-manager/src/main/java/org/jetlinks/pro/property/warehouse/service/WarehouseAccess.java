package org.jetlinks.pro.property.warehouse.service;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.core.command.CommandSupport;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.property.base.command.QueryPropertyEmployeePageCommand;
import org.jetlinks.pro.property.base.command.QueryPropertyProjectCommand;
import org.jetlinks.pro.property.base.command.QueryPropertyProjectOptionsCommand;
import org.jetlinks.pro.property.base.command.QueryPropertyProjectOrganizationsCommand;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.jetlinks.pro.property.base.user.PropertyEmployeeInfo;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;

/** The base directory owns project, organization, and user asset authorization. */
@Service
public class WarehouseAccess {
    public Mono<List<PropertyProjectInfo>> projectOptions() {
        return support(QueryPropertyProjectOptionsCommand.SERVICE_ID)
                .flatMapMany(service -> service.execute(new QueryPropertyProjectOptionsCommand()))
                .collectList();
    }

    public Mono<List<String>> projects(String projectId) {
        return projectId == null || projectId.isBlank()
                ? projectOptions().map(rows -> rows.stream().map(PropertyProjectInfo::id).toList())
                : project(projectId).map(value -> List.of(value.id()));
    }

    public Mono<PropertyProjectInfo> project(String projectId) {
        if (projectId == null || projectId.isBlank()) return Mono.error(new AccessDenyException.NoStackTrace());
        var command = new QueryPropertyProjectCommand();
        command.setProjectId(projectId);
        return support(QueryPropertyProjectCommand.SERVICE_ID)
                .flatMap(service -> service.execute(command))
                .switchIfEmpty(Mono.error(AccessDenyException.NoStackTrace::new));
    }

    /** A warehouse write affects the project asset, independent of the selected employees. */
    public Mono<PropertyProjectInfo> writableProject(String projectId) {
        return project(projectId).flatMap(project -> AssetsHolder.assertPermission(
                AssetType.of("space"), project.id(), CrudAssetPermission.save).thenReturn(project));
    }

    public Mono<List<PropertyOrganizationInfo>> organizations(String projectId) {
        var command = new QueryPropertyProjectOrganizationsCommand();
        command.setProjectId(projectId);
        return support(QueryPropertyProjectOrganizationsCommand.SERVICE_ID)
                .flatMapMany(service -> service.execute(command)).collectList();
    }

    public Mono<PropertyOrganizationInfo> organization(String projectId, String organizationId) {
        return organizations(projectId).flatMapIterable(rows -> rows)
                .filter(row -> row.getId().equals(organizationId)).next()
                .switchIfEmpty(Mono.error(AccessDenyException.NoStackTrace::new));
    }

    public Mono<PagerResult<PropertyEmployeeInfo>> employees(String projectId, String keyword,
                                                             int pageIndex, int pageSize) {
        var builder = QueryParamEntity.newQuery();
        if (keyword != null && !keyword.isBlank()) {
            builder.like("name", "%" + keyword.trim() + "%");
        }
        var query = builder.orderByAsc("name").orderByAsc("id").getParam();
        query.setPageIndex(pageIndex);
        query.setPageSize(pageSize);
        return employees(projectId, query);
    }

    public Mono<PropertyEmployeeInfo> employee(String projectId, String userId) {
        if (userId == null || userId.isBlank()) return Mono.error(WarehouseErrors.invalid("employee_required"));
        var query = QueryParamEntity.newQuery().where("id", userId).getParam();
        query.setPageSize(1);
        return employees(projectId, query)
                .flatMap(page -> Mono.justOrEmpty(page.getData().stream().findFirst()))
                .switchIfEmpty(Mono.error(AccessDenyException.NoStackTrace::new));
    }

    private Mono<PagerResult<PropertyEmployeeInfo>> employees(String projectId, QueryParamEntity query) {
        if (projectId == null || projectId.isBlank()) return Mono.error(new AccessDenyException.NoStackTrace());
        var command = new QueryPropertyEmployeePageCommand();
        command.setProjectId(projectId);
        command.setQuery(query);
        return support(QueryPropertyEmployeePageCommand.SERVICE_ID).flatMap(service -> service.execute(command));
    }

    private Mono<CommandSupport> support(String serviceId) {
        return PropertyPartition.authenticated()
                .then(Mono.defer(() -> CommandSupportManagerProviders.getCommandSupport(serviceId)))
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("Property directory is unavailable")));
    }
}
