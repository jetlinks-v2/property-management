package org.jetlinks.pro.patrol.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.authorization.annotation.QueryAction;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.patrol.service.PatrolRepairBridge;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairRequest;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairOptions;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairTicket;
import org.jetlinks.pro.patrol.service.PatrolAnomalyService;
import org.jetlinks.pro.patrol.service.PatrolAnomalyService.Filter;
import org.jetlinks.pro.patrol.service.PatrolAnomalyService.Row;
import org.jetlinks.pro.patrol.service.PatrolAnomalyService.Status;
import org.jetlinks.pro.patrol.service.PatrolAnomalyService.Totals;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDate;

@RestController
@RequiredArgsConstructor
@RequestMapping("/park/patrol/anomalies")
@Resource(id = "patrol-execution", name = "巡更执行记录")
public class PatrolAnomalyController {
    private final PatrolAnomalyService anomalies;
    private final PatrolRepairBridge repairs;

    public record Request(@Size(max = 128) String point, LocalDate from, LocalDate to,
                          Status status, int pageIndex, Integer pageSize) {}

    @PostMapping("/_query")
    @QueryAction
    public Mono<PagerResult<Row>> page(@RequestBody @Valid Request request) {
        return anomalies.page(new Filter(request.point(), request.from(), request.to(), request.status()),
                request.pageIndex(), request.pageSize() == null ? 20 : request.pageSize());
    }

    @PostMapping("/export")
    @QueryAction
    public Mono<ResponseEntity<byte[]>> export(@RequestBody @Valid Request request) {
        return anomalies.exportRows(new Filter(request.point(), request.from(), request.to(), request.status()))
                .flatMap(rows -> Mono.fromCallable(() -> PatrolAnomalyExport.write(rows))
                        .subscribeOn(Schedulers.boundedElastic()))
                .map(bytes -> ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=patrol-anomalies.xlsx")
                        .body(bytes));
    }

    @GetMapping("/summary")
    @QueryAction
    public Mono<Totals> totals() {
        return anomalies.totals();
    }

    @GetMapping("/{id}")
    @QueryAction
    public Mono<Row> detail(@PathVariable String id) {
        return anomalies.detail(id);
    }

    @GetMapping("/{id}/repair-options")
    @ResourceAction(id = "transferRepair", name = "巡更异常转报事")
    public Mono<PatrolRepairOptions> options(@PathVariable String id) {
        return repairs.options(id);
    }

    @PostMapping("/{id}/repair")
    @ResourceAction(id = "transferRepair", name = "巡更异常转报事")
    public Mono<PatrolRepairTicket> transfer(@PathVariable String id, @RequestBody @Valid PatrolRepairRequest request) {
        return repairs.transfer(id, request);
    }

    @GetMapping("/{id}/repair")
    @QueryAction
    public Mono<PatrolRepairTicket> repair(@PathVariable String id) {
        return repairs.linked(id);
    }
}
