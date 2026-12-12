package org.jetlinks.pro.property.base.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.entity.PropertyOrganizationEntity;
import org.jetlinks.pro.property.base.organization.OrganizationSyncResult;
import org.jetlinks.pro.property.base.service.OrganizationSyncService;
import org.jetlinks.pro.property.base.service.PropertyOrganizationService;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.util.List;

/** 基础模块的受控组织接口；所有业务前端共用，不暴露通用组织编辑/物理删除。 */
@RestController
@RequestMapping("/property/organization")
@Resource(id = "property-organization", name = "物业组织配置")
@Authorize
@RequiredArgsConstructor
@Tag(name = "物业组织配置")
public class PropertyOrganizationController {
    private final PropertyOrganizationService organizations;
    private final OrganizationSyncService sync;
    private final org.jetlinks.pro.property.base.service.PropertyProjectSealService seals;

    @PutMapping(value = "/{id}/project-seal", consumes = "multipart/form-data")
    // 与既有项目章按钮及引用接口保持同一动作；避免与组织查询或同步权限混用。
    @ResourceAction(id = "seal", name = "维护项目章")
    @Operation(summary = "仅项目组织可上传PNG或JPEG章图片")
    public Mono<PropertyOrganizationEntity> uploadSeal(@PathVariable String id, @RequestParam long version,
            @RequestPart("file") org.springframework.http.codec.multipart.FilePart file) {
        return seals.upload(id, version, file);
    }

    @DeleteMapping("/{id}/project-seal")
    @ResourceAction(id = "seal", name = "维护项目章")
    public Mono<PropertyOrganizationEntity> removeSeal(@PathVariable String id, @RequestParam long version) {
        return seals.remove(id, version);
    }

    @GetMapping("/{id}/project-seal")
    @ResourceAction(id = "query", name = "查询")
    public Mono<org.springframework.http.ResponseEntity<byte[]>> readSeal(@PathVariable String id) {
        return seals.read(id).map(seal -> org.springframework.http.ResponseEntity.ok()
            .contentType(org.springframework.http.MediaType.parseMediaType(seal.mediaType()))
            .cacheControl(org.springframework.http.CacheControl.noStore().cachePrivate()).body(seal.content()))
            .defaultIfEmpty(org.springframework.http.ResponseEntity.notFound().build());
    }


    @GetMapping("/_tree")
    @ResourceAction(id = "query", name = "查询")
    @Operation(summary = "获取有权访问的物业组织树")
    public Mono<List<PropertyOrganizationEntity>> tree() {
        return organizations.tree();
    }

    @GetMapping("/{id}")
    @ResourceAction(id = "query", name = "查询")
    @Operation(summary = "查看组织详情")
    public Mono<PropertyOrganizationEntity> detail(@PathVariable String id) {
        return organizations.detail(id);
    }

    @PostMapping("/_sync")
    @ResourceAction(id = "sync", name = "同步组织")
    @Operation(summary = "触发固定 SaaS 来源的全量组织同步")
    public Mono<OrganizationSyncResult> synchronize() {
        return sync.synchronize();
    }

    @GetMapping("/_sync/status")
    @ResourceAction(id = "query", name = "查询")
    @Operation(summary = "获取最近组织同步状态")
    public Mono<OrganizationSyncService.Status> status() {
        return sync.status();
    }
}
