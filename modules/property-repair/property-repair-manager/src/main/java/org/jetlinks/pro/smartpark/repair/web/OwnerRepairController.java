package org.jetlinks.pro.smartpark.repair.web;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.jetlinks.pro.smartpark.repair.service.OwnerRepairService;
import org.jetlinks.pro.smartpark.repair.service.OwnerRepairService.*;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

@RestController
@Authorize
@RequiredArgsConstructor
@RequestMapping("/repair/owner/projects/{project}/spaces/{space}")
public class OwnerRepairController {
    private final OwnerRepairService repairs;

    @GetMapping("/options")
    public Mono<Options> options(@PathVariable String project, @PathVariable String space) {
        return repairs.options(project, space);
    }

    @GetMapping("/orders")
    public Mono<Page> list(@PathVariable String project, @PathVariable String space,
                           @RequestParam(defaultValue="0") int pageIndex, @RequestParam(defaultValue="20") int pageSize) {
        return repairs.list(project, space, pageIndex, pageSize);
    }

    @PostMapping("/orders")
    public Mono<Row> create(@PathVariable String project, @PathVariable String space, @Valid @RequestBody Input input) {
        return repairs.create(project, space, input);
    }

    @GetMapping("/orders/{id}")
    public Mono<Detail> detail(@PathVariable String project, @PathVariable String space, @PathVariable String id) {
        return repairs.detail(project, space, id);
    }

    @PostMapping("/orders/{id}/urge")
    public Mono<Row> urge(@PathVariable String project, @PathVariable String space, @PathVariable String id,
                          @Valid @RequestBody Urge input) {
        return repairs.urge(project, space, id, input);
    }
}
