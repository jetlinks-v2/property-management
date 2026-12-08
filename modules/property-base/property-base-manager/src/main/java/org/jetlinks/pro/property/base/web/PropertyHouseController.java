package org.jetlinks.pro.property.base.web;

import lombok.RequiredArgsConstructor;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.jetlinks.pro.property.base.command.PropertyHouseholdCommandSupport;
import org.jetlinks.pro.property.base.command.QueryPropertyHouseholdsCommand;
import org.jetlinks.pro.property.base.house.PropertyHouseholdInfo;
import reactor.core.publisher.Flux;

import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.service.ArchiveExcelService;
import org.jetlinks.pro.property.base.service.PropertyHouseService;
import org.springframework.http.MediaType;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.Mono;

/** 房屋资料专用接口；逻辑删除扩展记录，不能修改或删除 SaaS 空间节点。 */
@RestController
@RequestMapping("/property/house")
@Resource(id = "property-house", name = "物业空间档案")
@Authorize
@RequiredArgsConstructor
public class PropertyHouseController {
    private final PropertyHouseService houses;
    private final ArchiveExcelService excel;
    private final ArchiveScope scope;
    private final PropertyHouseholdCommandSupport households;

    /** 双向只读关系查询与业务RPC共用权限、历史及逻辑删除过滤。 */
    @GetMapping("/{spaceId}/customers")
    @ResourceAction(id = "query", name = "查询")
    public Flux<PropertyHouseholdInfo> customers(
            @RequestParam String projectId, @PathVariable String spaceId) {
        var command = new QueryPropertyHouseholdsCommand();
        command.setProjectId(projectId);
        command.setSpaceId(spaceId);
        return households.query(command);
    }


    @PostMapping("/_query")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<PropertyHouseService.HouseView>> query(
            @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String rootId,
            @RequestParam(required = false) String spaceId,
            @RequestBody QueryParamEntity query) {
        return scope.forArchive(projectId, rootId, archiveId ->
                houses.query(archiveId, spaceId, query));
    }

    @GetMapping("/{spaceId}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PropertyHouseService.HouseView> detail(
            @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String rootId,
            @PathVariable String spaceId) {
        return scope.forArchive(projectId, rootId, archiveId ->
                houses.detail(archiveId, spaceId));
    }

    @PutMapping("/{spaceId}")
    @ResourceAction(id = "save", name = "保存")
    public Mono<PropertyHouseService.HouseView> save(
            @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String rootId,
            @PathVariable String spaceId,
            @RequestBody PropertyHouseService.HouseWrite input) {
        return scope.forArchive(projectId, rootId, archiveId ->
                houses.save(archiveId, spaceId, input));
    }

    @DeleteMapping("/{spaceId}")
    @ResourceAction(id = "delete", name = "删除")
    public Mono<Void> delete(
            @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String rootId,
            @PathVariable String spaceId,
            @RequestParam long version) {
        return scope.forArchive(projectId, rootId, archiveId ->
                houses.delete(archiveId, spaceId, version));
    }

    @GetMapping("/template.xlsx")
    @ResourceAction(id = "import", name = "导入")
    public Mono<Void> template(@RequestParam(required = false) String projectId,
            @RequestParam(required = false) String rootId, ServerHttpResponse response) {
        return scope.forArchive(projectId, rootId, archiveId ->
                excel.template(archiveId, "house")
                .flatMap(document -> excel.write(document, response)));
    }

    @PostMapping(value = "/_import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResourceAction(id = "import", name = "导入")
    public Mono<PropertyHouseService.ImportResult> importFile(
            @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String rootId,
            @RequestPart("file") FilePart file) {
        return scope.forArchive(projectId, rootId, archiveId ->
                excel.importHouses(archiveId, file));
    }

    @PostMapping("/_export")
    @ResourceAction(id = "export", name = "导出")
    public Mono<Void> export(
            @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String rootId,
            @RequestParam(required = false) String spaceId,
            @RequestBody QueryParamEntity query,
            ServerHttpResponse response) {
        return scope.forArchive(projectId, rootId, archiveId ->
                excel.exportHouses(archiveId, spaceId, query)
                .flatMap(document -> excel.write(document, response)));
    }
}
