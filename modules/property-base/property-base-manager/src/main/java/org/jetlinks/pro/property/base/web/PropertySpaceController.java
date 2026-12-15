package org.jetlinks.pro.property.base.web;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.command.PropertyEmployeeCommandSupport;
import org.jetlinks.pro.property.base.command.QueryPropertyEmployeePageCommand;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.jetlinks.pro.property.base.service.PropertySpaceService;
import org.jetlinks.pro.property.base.service.SpaceSyncService;
import org.jetlinks.pro.property.base.space.SpaceSyncResult;
import org.jetlinks.pro.property.base.space.SpaceSyncStatus;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.Mono;

import java.util.List;

/** 空间结构只读，唯一维护动作是组织关联；同步固定使用 SaaS 命令来源。 */
@RestController
@RequestMapping("/property/space")
@Resource(id = "property-space", name = "物业空间配置")
@Authorize
@RequiredArgsConstructor
public class PropertySpaceController {
    private final PropertySpaceService spaces;
    private final ArchiveScope scope;
    private final SpaceSyncService sync;
    private final PropertyEmployeeCommandSupport employees;

    @GetMapping("/_projects")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<ArchiveScope.ProjectOption>> projects(
            @RequestParam(name = "organizationId", required = false) String organizationId,
            @RequestParam(name = "includeDescendants", defaultValue = "false") boolean includeDescendants) {
        return scope.projects(organizationId, includeDescendants);
    }

    @GetMapping("/{projectId}/organizations")
    @ResourceAction(id = "query", name = "查询")
    @Operation(summary = "查询空间根节点绑定的组织及有权访问的下级组织")
    public Mono<List<DirectoryOption>> projectOrganizations(@PathVariable String projectId) {
        return scope.projectOrganizations(projectId)
                .map(rows -> rows.stream().map(row -> new DirectoryOption(row.getId(), row.getName())).toList());
    }

    @GetMapping("/{projectId}/employees")
    @ResourceAction(id = "query", name = "查询")
    @Operation(summary = "按姓名分页查询项目组织范围内的有效员工")
    public Mono<PagerResult<DirectoryOption>> projectEmployees(
            @PathVariable String projectId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int pageIndex,
            @RequestParam(defaultValue = "20") int pageSize) {
        // 员工命令也支持全局查询，项目选人必须显式限定空间根节点。
        if (projectId == null || projectId.isBlank()) return Mono.error(ArchiveScope.error("project_required", 400));
        var builder = QueryParamEntity.newQuery();
        if (keyword != null && !keyword.isBlank()) builder.like("name", "%" + keyword.trim() + "%");
        var query = builder.orderByAsc("name").orderByAsc("id").getParam();
        query.setPageIndex(pageIndex);
        query.setPageSize(pageSize);
        var command = new QueryPropertyEmployeePageCommand();
        command.setProjectId(projectId);
        command.setQuery(query);
        return employees.query(command).map(page -> {
            var result = new PagerResult<>(page.getTotal(), page.getData().stream()
                    .map(row -> new DirectoryOption(row.id(), row.name())).toList());
            result.setPageIndex(page.getPageIndex());
            result.setPageSize(page.getPageSize());
            return result;
        });
    }

    public record DirectoryOption(String id, String name) {}

    @GetMapping("/_archive-tree")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<PropertySpaceService.SpaceView>> archiveTree() {
        return spaces.archiveTree();
    }

    @GetMapping("/_roots")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<PropertySpaceService.SpaceView>> roots() {
        return spaces.roots();
    }

    @GetMapping("/_tree")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<PropertySpaceService.SpaceView>> tree(
            @RequestParam String projectId,
            @RequestParam(defaultValue = "false") boolean customerBound) {
        return customerBound ? spaces.customerTree(projectId) : spaces.tree(projectId);
    }

    @PutMapping("/{rootId}/organization")
    @ResourceAction(id = "save", name = "关联空间")
    public Mono<PropertySpaceService.SpaceView> bind(
            @PathVariable String rootId, @Valid @RequestBody BindingUpdate input) {
        return spaces.bind(rootId, input.organizationId(), input.version());
    }

    @PutMapping("/_bind")
    @ResourceAction(id = "save", name = "关联空间")
    public Mono<List<PropertySpaceService.SpaceView>> bindAll(@Valid @RequestBody BatchBindingUpdate input) {
        return spaces.bindAll(input.organizationId(), input.items().stream()
                .map(item -> new PropertySpaceService.RootBinding(item.rootId(), item.version()))
                .toList());
    }

    @GetMapping("/{rootId}/_tree")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<PropertySpaceService.SpaceView>> rootTree(@PathVariable String rootId) {
        return spaces.rootTree(rootId);
    }

    @PostMapping("/_sync")
    @ResourceAction(id = "sync", name = "同步空间")
    public Mono<SpaceSyncResult> synchronize() {
        return sync.synchronize();
    }

    @GetMapping("/_sync/status")
    @ResourceAction(id = "query", name = "查询")
    public Mono<SpaceSyncStatus> status() {
        return sync.status();
    }

    public record BatchBindingUpdate(
            @NotBlank String organizationId,
            @NotNull @Size(min = 1, max = 1) List<@NotNull @Valid BindingItem> items) {}

    public record BindingItem(@NotBlank String rootId, @NotNull @Min(0) Long version) {}

    public record BindingUpdate(
            @com.fasterxml.jackson.annotation.JsonProperty(required = true) String organizationId,
            @NotNull @Min(0) Long version) {}
}
