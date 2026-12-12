package org.jetlinks.pro.property.warehouse.web;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.jetlinks.pro.property.base.user.PropertyEmployeeInfo;
import org.jetlinks.pro.property.warehouse.service.WarehouseAccess;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.util.List;

@RestController
@RequestMapping("/property/warehouse/projects")
@Resource(id = "property-warehouse-directory", name = "仓库项目和人员目录")
@Authorize
@RequiredArgsConstructor
public class WarehouseDirectoryController {
    private final WarehouseAccess access;

    @GetMapping
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<PropertyProjectInfo>> projects() {
        return access.projectOptions();
    }

    @GetMapping("/{projectId}/organizations")
    @ResourceAction(id = "query", name = "查询")
    public Mono<List<Person>> organizations(@PathVariable String projectId) {
        return access.organizations(projectId)
                .map(rows -> rows.stream().map(row -> new Person(row.getId(), row.getName())).toList());
    }

    @GetMapping("/{projectId}/employees")
    @ResourceAction(id = "query", name = "查询")
    public Mono<PagerResult<Person>> employees(
            @PathVariable String projectId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int pageIndex,
            @RequestParam(defaultValue = "20") int pageSize) {
        return access.employees(projectId, keyword, pageIndex, pageSize).map(page -> {
            var result = new PagerResult<Person>(
                    page.getTotal(), page.getData().stream().map(Person::from).toList());
            result.setPageIndex(page.getPageIndex());
            result.setPageSize(page.getPageSize());
            return result;
        });
    }

    public record Person(String id, String name) {
        static Person from(PropertyEmployeeInfo employee) {
            return new Person(employee.id(), employee.name());
        }
    }
}
