package org.jetlinks.pro.property.base.web;

import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.service.PropertySpaceProfileService;
import org.jetlinks.pro.property.base.service.PropertySpaceProfileService.Change;
import org.jetlinks.pro.property.base.service.PropertySpaceProfileService.Directory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.List;

/** 复用房屋管理的查询及保存权限，不开放镜像或房屋资料的写入口。 */
@RestController
@RequestMapping("/property/house/{projectId}/space-profiles")
@Resource(id = "property-house", name = "物业空间档案")
@Authorize
@RequiredArgsConstructor
public class PropertySpaceProfileController {
    private final PropertySpaceProfileService profiles;

    @GetMapping
    @ResourceAction(id = "query", name = "查询")
    @Operation(summary = "查询项目的物业空间分类、选项与可维护范围")
    public Mono<Directory> list(@PathVariable String projectId) {
        return profiles.list(projectId);
    }

    @PutMapping
    @ResourceAction(id = "save", name = "保存")
    @Operation(summary = "单个或批量设置物业空间分类")
    public Mono<Void> save(@PathVariable String projectId, @RequestBody List<Change> changes) {
        return profiles.save(projectId, changes);
    }
}
