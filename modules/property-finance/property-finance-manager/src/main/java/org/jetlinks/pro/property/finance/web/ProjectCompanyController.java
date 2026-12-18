package org.jetlinks.pro.property.finance.web;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.finance.service.ProjectCompanyService;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** 每个入口同时检查菜单动作及目标项目组织资产，不允许通过关系 ID 跨项目操作。 */
@RestController
@RequestMapping("/property/finance/projects/{projectId}/companies")
@Resource(id = "property-finance-project-company", name = "项目开票公司关联")
@Authorize
@RequiredArgsConstructor
public class ProjectCompanyController {
    private final ProjectCompanyService service;

    @GetMapping
    @ResourceAction(id = "query", name = "查询")
    public Flux<ProjectCompanyService.Row> list(@PathVariable String projectId) {
        return service.list(projectId);
    }

    @GetMapping("/{id}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<org.jetlinks.pro.property.finance.service.InvoiceCompanyService.Detail> detail(
            @PathVariable String projectId, @PathVariable String id) {
        return service.detail(projectId, id);
    }

    @PutMapping("/{id}/default")
    @ResourceAction(id = "save", name = "设置默认")
    public Mono<Void> setDefault(
            @PathVariable String projectId, @PathVariable String id, @RequestBody Version input) {
        if (input.version() == null || input.version() < 0)
            return Mono.error(
                    org.jetlinks.pro.property.finance.service.FinanceScope.error(
                            "version_required", 400));
        return service.setDefault(projectId, id, input.version());
    }

    @DeleteMapping("/{id}")
    @ResourceAction(id = "save", name = "解除关联")
    public Mono<Void> unbind(
            @PathVariable String projectId, @PathVariable String id, @RequestParam long version) {
        return service.unbind(projectId, id, version);
    }



    public record Version(Long version) {}
}
