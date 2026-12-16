package org.jetlinks.pro.property.finance.web;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.authorization.annotation.*;
import org.jetlinks.pro.property.finance.entity.SubjectCategoryEntity;
import org.jetlinks.pro.property.finance.service.SubjectCategoryService;
import org.jetlinks.pro.property.finance.subject.SubjectCategoryInput;
import org.jetlinks.pro.property.finance.service.SubjectExcelService;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.jetlinks.pro.property.finance.entity.SubjectImportEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/property/finance/projects/{projectId}/subject-categories")
@Resource(id = "property-finance-subject-category", name = "收费科目目录")
@Authorize
@RequiredArgsConstructor
public class SubjectCategoryController {
    private final SubjectCategoryService service;

    private final SubjectExcelService excel;

    @GetMapping("/template.xlsx")
    @ResourceAction(id = "save", name = "保存")
    public Mono<Void> template(@PathVariable String projectId, ServerHttpResponse response) {
        response.getHeaders().set("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.getHeaders().set("Content-Disposition", "attachment; filename=project-categories.xlsx");
        return excel.categoryTemplate(projectId)
                .flatMap(bytes -> response.writeWith(Mono.just(response.bufferFactory().wrap(bytes))));
    }

    @PostMapping("/_import")
    @ResourceAction(id = "save", name = "保存")
    public Mono<SubjectExcelService.ImportResult> importFile(
            @PathVariable String projectId, @RequestPart("file") FilePart file) {
        return excel.importCategories(projectId, file);
    }

    @PostMapping("/imports/_query")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<SubjectImportEntity>> history(
            @PathVariable String projectId, @RequestBody QueryParamEntity input) {
        return excel.categoryRecords(projectId, input);
    }

    @GetMapping
    @ResourceAction(id = "query", name = "查询")
    public Flux<SubjectCategoryEntity> list(@PathVariable String projectId) {
        return service.list(projectId);
    }

    @PostMapping
    @ResourceAction(id = "save", name = "保存")
    public Mono<SubjectCategoryEntity> create(@PathVariable String projectId, @RequestBody SubjectCategoryInput input) {
        return service.create(projectId, input);
    }

    @PutMapping("/{id}")
    @ResourceAction(id = "save", name = "保存")
    public Mono<SubjectCategoryEntity> update(@PathVariable String projectId,
            @PathVariable String id, @RequestBody SubjectCategoryInput input) {
        return service.update(projectId, id, input);
    }

    @DeleteMapping("/{id}")
    @ResourceAction(id = "delete", name = "删除")
    public Mono<Void> delete(@PathVariable String projectId, @PathVariable String id, @RequestParam long version) {
        return service.delete(projectId, id, version);
    }
}
