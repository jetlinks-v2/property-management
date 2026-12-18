package org.jetlinks.pro.property.finance.web;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.api.crud.entity.*;
import org.hswebframework.web.authorization.annotation.*;
import org.jetlinks.pro.property.finance.service.ProjectSubjectService;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/property/finance/projects/{projectId}/subjects")
@Resource(id = "property-finance-project-subject", name = "项目收费科目")
@Authorize
@RequiredArgsConstructor
public class ProjectSubjectController {
    private final ProjectSubjectService service;
    private final org.jetlinks.pro.property.finance.service.ProjectFeeInitializer defaults;

    @PostMapping("/_supplement")
    @ResourceAction(id = "save", name = "维护项目科目")
    public Mono<org.jetlinks.pro.property.finance.service.ProjectFeeInitializer.Result> supplement(
            @PathVariable String projectId) {
        return defaults.supplement(projectId);
    }

    @PutMapping("/{id}/_builtin")
    @ResourceAction(id = "save", name = "维护项目科目")
    public Mono<Void> editBuiltin(@PathVariable String projectId, @PathVariable String id,
                                  @RequestBody ProjectSubjectService.BuiltinEdit input) {
        return service.editBuiltin(projectId, id, input);
    }

    @PostMapping("/_query")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<ProjectSubjectService.Row>> query(
            @PathVariable String projectId,
            @RequestBody QueryParamEntity input,
            @RequestParam(required = false) String categoryId,
            @RequestParam(defaultValue = "false") boolean repairOnly) {
        if (repairOnly) return service.repairSubjects(projectId, input, categoryId);
        return service.query(projectId, input, categoryId);
    }

    @GetMapping("/{id}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<ProjectSubjectService.Row> detail(
            @PathVariable String projectId, @PathVariable String id) {
        return service.detail(projectId, id);
    }

    private final org.jetlinks.pro.property.finance.service.TaxItemService taxes;
    private final org.jetlinks.pro.property.finance.service.ProjectCompanyService companies;

    @GetMapping("/_companies")
    @ResourceAction(id = "query", name = "查询")
    public reactor.core.publisher.Flux<org.jetlinks.pro.property.finance.service.ProjectCompanyService.Row>
            options(@PathVariable String projectId) {
        return companies.list(projectId);
    }

    @PostMapping("/tax-options/_query")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<org.jetlinks.pro.property.finance.entity.TaxItemEntity>> options(
            @PathVariable String projectId, @RequestBody QueryParamEntity input, @RequestParam String companyId) {
        input.toNestQuery(q -> q.and("companyId", companyId).and("enabled", true));
        return taxes.query(projectId, input);
    }

    @PutMapping("/_invoice")
    @ResourceAction(id = "save", name = "维护项目科目")
    public Mono<Void> configure(@PathVariable String projectId, @RequestBody ProjectSubjectService.TaxBinding input) {
        return service.configure(projectId, input);
    }

    @DeleteMapping("/{id}")
    @ResourceAction(id = "delete", name = "删除")
    public Mono<Void> delete(
            @PathVariable String projectId, @PathVariable String id, @RequestParam long version) {
        return service.delete(projectId, id, version);
    }
}
