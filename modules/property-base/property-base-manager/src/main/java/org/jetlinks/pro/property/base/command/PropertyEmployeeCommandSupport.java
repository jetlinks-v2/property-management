package org.jetlinks.pro.property.base.command;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.authorization.Dimension;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.jetlinks.core.annotation.command.CommandHandler;
import org.jetlinks.pro.annotation.command.CommandService;
import org.jetlinks.pro.property.base.service.ArchiveQuery;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.jetlinks.pro.property.base.service.SaasPersonSource;
import org.jetlinks.pro.property.base.user.PropertyEmployeeInfo;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.*;

@Component
@Authorize
@RequiredArgsConstructor
@CommandService(id = QueryPropertyEmployeePageCommand.SERVICE_ID, name = "物业员工服务")
public class PropertyEmployeeCommandSupport {
    private final SaasPersonSource persons;
    private final ArchiveScope archive;

    Flux<PropertyEmployeeInfo> candidates(String projectId, Collection<String> ids) {
        return archive.employeeOrganizations(projectId)
                .flatMapMany(orgs -> persons.employees(orgs, ids))
                .distinct(PropertyEmployeeInfo::id);
    }

    @CommandHandler(name = "查询有效员工")
    public Mono<PagerResult<PropertyEmployeeInfo>> query(QueryPropertyEmployeePageCommand command) {
        var query = command.getQuery().clone();
        query.setTotal(null);
        var terms = query.getTerms();
        var term = terms != null && terms.size() == 1 ? terms.get(0) : null;
        var ids = term != null && "id".equals(term.getColumn()) && "eq".equals(term.getTermType())
                && term.getValue() instanceof String id ? List.of(id) : List.<String>of();
        return candidates(command.getProjectId(), ids).collectList()
                .map(rows -> ArchiveQuery.page(rows, query, Set.of("id", "name", "telephone", "username")));
    }

    @CommandHandler(name = "读取本人有效员工身份")
    public Mono<PropertyEmployeeInfo> current(GetCurrentPropertyEmployeeCommand command) {
        return archive.authenticated().flatMap(auth -> {
            var ids = auth.getDimensions("person").stream().map(Dimension::getId).distinct().toList();
            if (ids.isEmpty()) return Mono.empty();
            return candidates(command.getProjectId(), ids)
                    .filter(person -> person.userIds().contains(auth.getUser().getId()))
                    .singleOrEmpty();
        });
    }
}
