package org.jetlinks.pro.property.finance.web;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.*;
import org.jetlinks.pro.property.finance.service.*;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import java.time.*;

@RestController
@RequiredArgsConstructor
@Authorize
@RequestMapping("/property/finance/projects/{projectId}/aggregate")
@Resource(id = "property-finance-temporary", name = "临时收款")
public class AggregateCollectionController {
    private final AggregateCollectionService service;
    private final BillingJobProperties properties;
    private final FinanceScope scope;

    private Mono<LocalDate> authorizedDate() {
        return scope.authenticated()
                .filter(auth -> auth.hasPermission("property-finance-funds", "topup"))
                .switchIfEmpty(Mono.error(FinanceScope.error("permission_denied", 403)))
                .map(auth -> LocalDate.now(ZoneId.of(properties.getZone())));
    }

    @PostMapping("/_preview")
    @ResourceAction(id = "collect", name = "收款")
    public Mono<AggregateCollectionService.Preview> preview(
            @PathVariable String projectId, @RequestBody AggregateCollectionService.Input input) {
        return authorizedDate().flatMap(date -> service.preview(projectId, input, date));
    }

    @PostMapping("/_collect")
    @ResourceAction(id = "collect", name = "收款")
    public Mono<AggregateCollectionService.Result> collect(
            @PathVariable String projectId, @RequestBody AggregateCollectionService.Submission input) {
        return authorizedDate().flatMap(date -> service.collect(projectId, input, date));
    }
}
