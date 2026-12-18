package org.jetlinks.pro.property.finance.web;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.api.crud.entity.*;
import org.hswebframework.web.authorization.annotation.*;
import org.jetlinks.pro.property.finance.entity.CorrectionEntity;
import org.jetlinks.pro.property.finance.service.*;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.Mono;

import java.time.*;

@RestController
@RequiredArgsConstructor
@Authorize
@RequestMapping("/property/finance/projects/{projectId}/write-offs")
@Resource(id = "property-finance-receivable", name = "应收款管理")
public class WriteOffController {
    private final CorrectionService service;
    private static final String KIND_ID = "writeOff";

    @PostMapping("/_query")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<CorrectionEntity>> query(
            @PathVariable String projectId, @RequestBody CorrectionService.Page page) {
        return service.query(projectId, KIND_ID, page);
    }

    @PostMapping("/_preview")
    @ResourceAction(id = "writeOff", name = "申请欠费核销")
    public Mono<CorrectionService.Preview> preview(
            @PathVariable String projectId, @RequestBody CorrectionService.Input input) {
        return service.preview(projectId, KIND_ID, input);
    }

    @PostMapping("/_apply")
    @ResourceAction(id = "writeOff", name = "申请欠费核销")
    public Mono<CorrectionEntity> apply(
            @PathVariable String projectId, @RequestBody CorrectionService.Input input) {
        return service.apply(projectId, KIND_ID, input);
    }

    @PostMapping("/{id}/_review")
    @ResourceAction(id = "writeOffReview", name = "审核欠费核销")
    public Mono<Void> review(@PathVariable String projectId, @PathVariable String id,
                             @RequestBody CorrectionService.Decision input) {
        return service.review(projectId, KIND_ID, id, input);
    }
}
