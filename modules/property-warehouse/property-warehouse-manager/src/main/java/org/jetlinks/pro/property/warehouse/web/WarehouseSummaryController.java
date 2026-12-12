package org.jetlinks.pro.property.warehouse.web;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.warehouse.service.WarehouseSummary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.Map;

@RestController
@RequestMapping("/property/warehouse/summary")
@Resource(id = "property-warehouse-summary", name = "仓储统计")
@Authorize
@RequiredArgsConstructor
public class WarehouseSummaryController {
    private final WarehouseSummary summaries;

    @GetMapping("/{view}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<Map<String, Number>> query(@PathVariable WarehouseSummary.View view,
                                         @RequestParam(required = false) String projectId) {
        return summaries.query(view, projectId);
    }
}
