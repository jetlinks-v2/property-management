package org.jetlinks.pro.property.finance.web;

import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.archive.PropertyHouseContext;
import org.jetlinks.pro.property.base.archive.PropertyHousePage;
import org.jetlinks.pro.property.base.archive.PropertyParkingOption;
import org.jetlinks.pro.property.finance.entity.ParkingChangeEntity;
import org.jetlinks.pro.property.finance.service.ParkingChargeService;
import org.jetlinks.pro.property.finance.service.ParkingChargeService.*;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

@RestController
@Authorize
@RequiredArgsConstructor
@Resource(id = "property-finance-parking", name = "车位管理")
@RequestMapping("/property/finance/projects/{projectId}/parking")
public class ParkingChargeController {
    private final ParkingChargeService service;

    @PostMapping("/bookings/_query")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<Booking>> query(@PathVariable String projectId, @RequestBody QueryParamEntity query,
            @RequestParam(defaultValue = "false") boolean activeOnly) {
        return service.query(projectId, query, activeOnly);
    }

    @PostMapping("/history/{action}/_query")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<ParkingChangeEntity>> history(@PathVariable String projectId,
            @PathVariable Action action, @RequestBody QueryParamEntity query) {
        return service.history(projectId, action, query);
    }

    @GetMapping("/bookings/{id}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<Booking> detail(@PathVariable String projectId, @PathVariable String id) {
        return service.detail(projectId, id);
    }

    @GetMapping("/bookings/{id}/_inspect")
    @ResourceAction(id = "query", name = "查询")
    public Mono<Inspection> inspect(@PathVariable String projectId, @PathVariable String id) {
        return service.inspect(projectId, id);
    }

    @PostMapping("/bookings")
    @ResourceAction(id = "save", name = "新增办理")
    public Mono<Booking> create(@PathVariable String projectId, @RequestBody BookingInput input) {
        return service.create(projectId, input);
    }

    @PostMapping("/bookings/{id}/_transfer")
    @ResourceAction(id = "transfer", name = "办理迁移")
    public Mono<ParkingChangeEntity> transfer(@PathVariable String projectId, @PathVariable String id,
            @RequestBody ChangeInput input) {
        return service.change(projectId, id, Action.TRANSFER, input);
    }

    @PostMapping("/bookings/{id}/_terminate")
    @ResourceAction(id = "terminate", name = "办理退租")
    public Mono<ParkingChangeEntity> terminate(@PathVariable String projectId, @PathVariable String id,
            @RequestBody ChangeInput input) {
        return service.change(projectId, id, Action.TERMINATION, input);
    }

    @GetMapping("/garages")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<PropertyParkingOption>> garages(@PathVariable String projectId) {
        return service.parkingOptions(projectId, null);
    }

    @GetMapping("/garages/{garageId}/slots")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<PropertyParkingOption>> slots(@PathVariable String projectId, @PathVariable String garageId,
            @RequestParam LocalDate startsOn, @RequestParam(required = false) LocalDate endsOn) {
        return service.availableSlots(projectId, garageId, startsOn, endsOn);
    }

    @GetMapping("/subjects")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<SubjectChoice>> subjects(@PathVariable String projectId) {
        return service.subjectOptions(projectId).collectList();
    }

    @GetMapping("/standards")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<StandardChoice>> standards(@PathVariable String projectId, @RequestParam String subjectId) {
        return service.standardOptions(projectId, subjectId).collectList();
    }

    @GetMapping("/houses")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PropertyHousePage> houses(@PathVariable String projectId, @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int pageIndex, @RequestParam(defaultValue = "8") int pageSize) {
        return service.houses(projectId, keyword, pageIndex, pageSize);
    }

    @GetMapping("/houses/{spaceId}")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PropertyHouseContext> house(@PathVariable String projectId, @PathVariable String spaceId) {
        return service.house(projectId, spaceId);
    }
}
