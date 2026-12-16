package org.jetlinks.pro.property.base.command;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.authorization.annotation.Authorize;
import org.jetlinks.core.annotation.command.CommandHandler;
import org.jetlinks.pro.annotation.command.CommandService;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 项目只读公共边界，财务/巡更只依赖 core；沿用命令调用者 Authentication 与 AssetsHolder。
 *
 * @see QueryPropertyProjectCommand
 * @since 2.20.0
 */
@Component
@Authorize
@RequiredArgsConstructor
@CommandService(id = QueryPropertyProjectCommand.SERVICE_ID, name = "物业项目服务")
public class PropertyProjectCommandSupport {
    private final ArchiveScope scope;

    @CommandHandler(name = "查询物业项目", description = "按组织与空间资产权限查询空间根节点")
    public Mono<PropertyProjectInfo> queryProject(QueryPropertyProjectCommand command) {
        return scope.project(command.getProjectId())
                .map(project -> new PropertyProjectInfo(
                        project.root().getId(), project.root().getName(), project.organization().getId()));
    }

    @CommandHandler(name = "查询授权项目选项")
    public Flux<PropertyProjectInfo> options(QueryPropertyProjectOptionsCommand command) {
        return scope.projects(command.getOrganizationId(), true).flatMapIterable(rows -> rows)
                .map(project -> new PropertyProjectInfo(project.id(), project.name(), project.organizationId()));
    }

    @CommandHandler(name = "查询项目所属组织及下级")
    public Flux<PropertyOrganizationInfo> organizations(QueryPropertyProjectOrganizationsCommand command) {
        return scope.projectOrganizations(command.getProjectId()).flatMapIterable(rows -> rows).map(row -> {
            var info = new PropertyOrganizationInfo();
            info.setId(row.getId());
            info.setName(row.getName());
            return info;
        });
    }
}
