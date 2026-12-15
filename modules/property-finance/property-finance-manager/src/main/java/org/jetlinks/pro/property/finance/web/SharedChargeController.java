package org.jetlinks.pro.property.finance.web;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.archive.PropertyHouseContext;
import org.jetlinks.pro.property.base.archive.PropertyHousePage;
import org.jetlinks.pro.property.finance.entity.SharedChargeEntity;
import org.jetlinks.pro.property.finance.service.SharedChargeService;
import org.jetlinks.pro.property.finance.sharedcharge.SharedChargeInput;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

@RestController
@Authorize
@RequiredArgsConstructor
@Resource(id = "property-finance-shared-charge", name = "公摊计费")
@RequestMapping("/property/finance/projects/{projectId}/shared-charges")
public class SharedChargeController {
    private final SharedChargeService service;

    @PostMapping("/_query")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<SharedChargeEntity>> query(@PathVariable String projectId,
            @RequestBody QueryParamEntity query, @RequestParam(required = false) String spacePath) {
        return service.query(projectId, query, spacePath);
    }

    @GetMapping("/{id}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<SharedChargeService.Detail> detail(@PathVariable String projectId, @PathVariable String id) {
        return service.detail(projectId, id);
    }

    @GetMapping("/subjects")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<SubjectChoice>> subjects(@PathVariable String projectId) {
        return service.subjects(projectId).map(row -> new SubjectChoice(row.getId(), row.getName())).collectList();
    }

    @GetMapping("/_options")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<StandardChoice>> options(@PathVariable String projectId, @RequestParam String subjectId) {
        return service.options(projectId, subjectId).map(row -> new StandardChoice(row.getId(), row.getSubjectId(),
                row.getSubjectName(), row.getStandardName(), row.getBillingMethod(), row.getFormulaDisplay(),
                row.getPrice().toPlainString(), row.getExecuteDate(), row.getCancelDate())).collectList();
    }

    @GetMapping("/houses/{spaceId}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PropertyHouseContext> house(@PathVariable String projectId, @PathVariable String spaceId) {
        return service.house(projectId, spaceId);
    }

    @GetMapping("/houses")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PropertyHousePage> houses(@PathVariable String projectId,
            @RequestParam(required = false) String spaceId, @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int pageIndex, @RequestParam(defaultValue = "8") int pageSize) {
        return service.houses(projectId, spaceId, keyword, pageIndex, pageSize);
    }

    @PostMapping("/_preview")
    @ResourceAction(id = "query", name = "查询")
    public Mono<SharedChargeService.Detail> preview(@PathVariable String projectId, @RequestBody SharedChargeInput input) {
        return service.preview(projectId, input);
    }

    @PostMapping
    @ResourceAction(id = "save", name = "生成公摊应收")
    public Mono<SharedChargeService.Detail> create(@PathVariable String projectId, @RequestBody SharedChargeInput input) {
        return service.create(projectId, input);
    }

    public record SubjectChoice(String id, String name) {}

    public record StandardChoice(String id, String subjectId, String subjectName, String name,
            String mode, String formula, String price, String executeDate, String cancelDate) {}
}
