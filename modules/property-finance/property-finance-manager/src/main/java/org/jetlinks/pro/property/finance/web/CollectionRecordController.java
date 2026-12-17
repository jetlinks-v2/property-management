package org.jetlinks.pro.property.finance.web;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.*;
import org.jetlinks.pro.property.finance.report.AnalysisInput;
import org.jetlinks.pro.property.finance.service.CollectionRecordService;
import org.jetlinks.pro.property.finance.service.ReceivableBatchService;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

@RestController
@RequiredArgsConstructor
@Authorize
@RequestMapping("/property/finance")
@Resource(id = "property-finance-receivable", name = "应收款管理")
public class CollectionRecordController {
    private final CollectionRecordService records;

    @PostMapping("/projects/{projectId}/receivables/notice/_print")
    @ResourceAction(id = "print", name = "催缴打印")
    public Mono<Void> print(@PathVariable String projectId, @RequestBody ReceivableBatchService.Input input) {
        return records.recordPrint(projectId, input);
    }

    @PostMapping("/reports/collections/_query")
    @ResourceAction(id = "query", name = "查询")
    public Mono<CollectionRecordService.Page> query(@RequestBody AnalysisInput input) {
        return records.query(input);
    }
}
