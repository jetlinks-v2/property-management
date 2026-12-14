package org.jetlinks.pro.property.base.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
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

    @GetMapping("/_projects")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<ArchiveScope.ProjectOption>> projects(
            @RequestParam(name = "organizationId", required = false) String organizationId,
            @RequestParam(name = "includeDescendants", defaultValue = "false") boolean includeDescendants) {
        return scope.projects(organizationId, includeDescendants);
    }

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
