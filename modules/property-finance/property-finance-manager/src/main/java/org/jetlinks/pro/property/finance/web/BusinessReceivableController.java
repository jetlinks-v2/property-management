package org.jetlinks.pro.property.finance.web;

import java.time.LocalDate;
import java.time.ZoneId;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.*;
import org.jetlinks.pro.property.finance.business.BusinessReceivables.*;
import org.jetlinks.pro.property.finance.service.BillingJobProperties;
import org.jetlinks.pro.property.finance.service.BusinessReceivableService;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

@RestController
@RequiredArgsConstructor
@Authorize
@RequestMapping("/property/finance/projects/{projectId}/business-receivables")
@Resource(id = "property-finance-receivable", name = "应收款管理")
public class BusinessReceivableController {
    private final BusinessReceivableService service;
    private final BillingJobProperties billing;

    @GetMapping("/repair-price-list")
    public Mono<BusinessReceivableService.RepairPriceList> repairPriceList(@PathVariable String projectId) {
        return service.repairPriceList(projectId, LocalDate.now(ZoneId.of(billing.getZone())));
    }

    @PostMapping("/_preview")
    public Mono<Preview> preview(@PathVariable String projectId, @RequestBody Input input) {
        return service.preview(projectId, input, LocalDate.now(ZoneId.of(billing.getZone())));
    }

    @PostMapping
    public Mono<Bill> create(@PathVariable String projectId, @RequestBody Submission input) {
        return service.create(projectId, input, LocalDate.now(ZoneId.of(billing.getZone())));
    }

    @GetMapping("/status")
    @ResourceAction(id = "query", name = "查询")
    public Mono<Status> status(@PathVariable String projectId, @RequestParam String businessType,
            @RequestParam String businessId, @RequestParam(required = false) String requestId) {
        return service.status(projectId, businessType, businessId, requestId);
    }
}
