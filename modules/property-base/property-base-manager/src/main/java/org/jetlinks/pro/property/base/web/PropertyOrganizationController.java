package org.jetlinks.pro.property.base.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.entity.PlatformOrganization;
import org.jetlinks.pro.property.base.service.PropertyOrganizationService;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.util.List;

/** 基础模块的受控组织接口；所有业务前端共用，不暴露通用组织编辑/物理删除。 */
@RestController
@RequestMapping("/property/organization")
@Resource(id = "property-organization", name = "物业组织查询")
@Authorize
@RequiredArgsConstructor
@Tag(name = "物业组织查询")
public class PropertyOrganizationController {
    private final PropertyOrganizationService organizations;

    @GetMapping("/_tree")
    @ResourceAction(id = "query", name = "查询")
    @Operation(summary = "获取有权访问的物业组织树")
    public Mono<List<PlatformOrganization>> tree() {
        return organizations.tree();
    }

    @GetMapping("/{id}")
    @ResourceAction(id = "query", name = "查询")
    @Operation(summary = "查看组织详情")
    public Mono<PlatformOrganization> detail(@PathVariable String id) {
        return organizations.detail(id);
    }
}
