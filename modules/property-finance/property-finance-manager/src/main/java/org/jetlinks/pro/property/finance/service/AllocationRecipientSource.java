package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import org.hswebframework.web.api.crud.entity.*;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.property.base.command.QueryPropertyEmployeePageCommand;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.*;

/** 领用人来自基础项目员工目录，保留调用者的组织和用户资产权限。 */
@Component
public class AllocationRecipientSource {
    public record Recipient(String id, String username, String name) {}

    public Mono<Recipient> require(String projectId, String id) {
        if (id == null || id.isBlank() || id.length() > 64)
            return Mono.error(error("allocation_recipient_invalid", 400));
        var q = new QueryParamEntity();
        q.setPageSize(1);
        q.and("id", "eq", id);
        return page(projectId, q).flatMap(
                        p -> {
                            if (p.getTotal() != 1
                                    || p.getData() == null
                                    || p.getData().size() != 1
                                    || !id.equals(p.getData().get(0).id()))
                                return Mono.error(error("allocation_recipient_invalid", 400));
                            return Mono.just(p.getData().get(0));
                        });
    }

    public Mono<PagerResult<Recipient>> options(String projectId, int pageIndex, int pageSize, String keywords) {
        var q = new QueryParamEntity();
        q.setPageIndex(Math.max(0, pageIndex));
        q.setPageSize(Math.max(1, Math.min(50, pageSize)));
        q.orderBy("id");
        if (keywords != null && !keywords.isBlank()) {
            if (keywords.length() > 128)
                return Mono.error(error("allocation_recipient_invalid", 400));
            q.toNestQuery(
                    n ->
                            n.and("name", "like", "%" + keywords.trim() + "%")
                                    .or("username", "like", "%" + keywords.trim() + "%"));
        }
        return page(projectId, q);
    }

    private Mono<PagerResult<Recipient>> page(String projectId, QueryParamEntity query) {
        query.setPaging(true);
        query.setForUpdate(false);
        var command = new QueryPropertyEmployeePageCommand();
        command.setProjectId(projectId);
        command.setQuery(query);
        return CommandSupportManagerProviders.getCommandSupport(QueryPropertyEmployeePageCommand.SERVICE_ID)
                .switchIfEmpty(Mono.error(error("allocation_user_source_unavailable", 503)))
                .flatMap(s -> s.execute(command))
                .map(
                        p -> {
                            if (p.getData() == null || p.getData().size() > query.getPageSize())
                                throw error("allocation_user_source_unavailable", 502);
                            var out = new ArrayList<Recipient>();
                            for (var u : p.getData()) {
                                if (u.id() == null
                                        || u.id().length() > 64
                                        || u.username() == null
                                        || u.username().isBlank()
                                        || u.username().length() > 128)
                                    throw error("allocation_user_source_unavailable", 502);
                                var name =
                                        u.name() == null || u.name().isBlank()
                                                ? u.username()
                                                : u.name();
                                if (name.length() > 128)
                                    throw error("allocation_user_source_unavailable", 502);
                                out.add(new Recipient(u.id(), u.username(), name));
                            }
                            return PagerResult.of(p.getTotal(), out, query);
                        })
                .timeout(Duration.ofSeconds(10));
    }
}
