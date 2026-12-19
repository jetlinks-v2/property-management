package org.jetlinks.pro.property.base.message;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.core.param.Term;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.pro.assets.scope.AssetScopeActivation;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.jetlinks.pro.authorize.BusinessApplicationDimension;
import org.jetlinks.pro.property.base.command.PropertyDirectoryCommandSupport;
import org.jetlinks.pro.property.base.command.PropertyOwnerHouseCommandSupport;
import org.jetlinks.pro.property.base.command.QueryCurrentPropertyHousesCommand;
import org.jetlinks.pro.property.base.entity.PropertyInboxMessage;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** 收件箱只接受分页和白名单筛选，接收人、租户、应用均从认证上下文解析。 */
@RestController
@Authorize
@RequiredArgsConstructor
@RequestMapping("/property/inbox/{side:employee|owner}/{projectId}")
public class PropertyInboxController {
    private final PropertyInboxStore store;
    private final ArchiveScope archive;
    private final PropertyDirectoryCommandSupport directory;
    private final PropertyOwnerHouseCommandSupport houses;
    private final List<InboxVisibility> rules;

    public record Page(Integer pageIndex, Integer pageSize, String category, String module, Boolean unreadOnly) {}

    @PostMapping("/_query")
    public Mono<PagerResult<PropertyInboxMessage>> list(@PathVariable String side, @PathVariable String projectId,
                                                       @RequestBody Page body) {
        if (body.category() != null && !Set.of("todo", "alert", "notice").contains(body.category()))
            return Mono.error(ArchiveScope.error("invalid", 400));
        return scoped(side, projectId).flatMap(query -> {
            query.setPageIndex(Math.max(0, body.pageIndex() == null ? 0 : body.pageIndex()));
            query.setPageSize(Math.max(1, Math.min(100, body.pageSize() == null ? 20 : body.pageSize())));
            var filter = query.toNestQuery();
            if (body.category() != null) filter.and("category", body.category());
            if (body.module() != null) filter.and("module", body.module());
            if (Boolean.TRUE.equals(body.unreadOnly())) filter.isNull("readTime");
            filter.orderByDesc("createTime").orderByDesc("id");
            return store.queryPager(filter.getParam());
        });
    }

    @GetMapping("/unread")
    public Mono<Integer> unread(@PathVariable String side, @PathVariable String projectId) {
        return scoped(side, projectId).flatMap(q ->
                store.createQuery().setParam(q.toNestQuery().isNull("readTime").getParam()).count());
    }

    @PostMapping("/{id}/read")
    public Mono<Integer> read(@PathVariable String side, @PathVariable String projectId, @PathVariable String id) {
        return mark(side, projectId, id);
    }

    @PostMapping("/read-all")
    public Mono<Integer> all(@PathVariable String side, @PathVariable String projectId) {
        return mark(side, projectId, null);
    }

    private Mono<Integer> mark(String side, String project, String id) {
        return scoped(side, project).flatMap(q -> {
            var filter = q.toNestQuery().isNull("readTime");
            if (id != null) filter.and("id", id);
            return store.createUpdate().set("readTime", System.currentTimeMillis()).accept(filter.getParam()).execute();
        });
    }

    static QueryParamEntity personal(String tenant, String app, String project, String side, String user) {
        return QueryParamEntity.newQuery().where("tenantId", tenant).and("applicationId", app)
                .and("projectId", project).and("receiverType", side).and("receiverId", user)
                .and("deleted", false).getParam();
    }

    Mono<QueryParamEntity> scoped(String side, String project) {
        return Mono.zip(PropertyPartition.current(), AssetScopeContext.currentReactive()
                        .flatMap(c -> Mono.justOrEmpty(c.getScope(BusinessApplicationDimension.TYPE))), archive.authenticated())
                .filter(t -> t.getT3().getDimension(BusinessApplicationDimension.TYPE, t.getT2().id())
                        .filter(dimension -> !AssetScopeActivation.isScopeOnly(dimension)).isPresent())
                .switchIfEmpty(Mono.error(new AccessDenyException()))
                .flatMap(t -> {
                    String user = t.getT3().getUser().getId();
                    var q = personal(t.getT1(), t.getT2().id(), project, side, user);
                    if ("owner".equals(side)) return owner(q, project, user);
                    return directory.assertProject(project)
                            .then(employee(q, t.getT3().hasPermission("facility-message", "query")));
                });
    }

    private Mono<QueryParamEntity> owner(QueryParamEntity q, String project, String user) {
        var request = new QueryCurrentPropertyHousesCommand();
        request.setProjectId(project);
        return houses.current(request).map(rows -> rows.stream()
                        .filter(h -> project.equals(h.context().house().projectId()) &&
                                h.context().customers().stream().anyMatch(c ->
                                        user.equals(c.userId()) && "owner".equals(c.nature())))
                        .map(h -> h.context().house().spaceId()).distinct().toList())
                .filter(ids -> !ids.isEmpty()).switchIfEmpty(Mono.error(new AccessDenyException()))
                .map(ids -> rooms(q, ids));
    }

    static QueryParamEntity rooms(QueryParamEntity query, List<String> ids) {
        query.toQuery().nest().isNull("spaceId").or("spaceId","in",ids);
        return query;
    }

    Mono<QueryParamEntity> employee(QueryParamEntity q, boolean facilityAllowed) {
        var general = q.clone().toNestQuery().and("module", "not", "facility").getParam();
        if (!facilityAllowed) return Mono.just(general);
        return Flux.fromIterable(rules).filter(rule -> "facility".equals(rule.module()))
                .concatMap(rule -> rule.restrict(q.clone().toNestQuery().and("module", "facility").getParam()))
                .reduce(general, (combined, restricted) -> {
                    var branch = new Term();
                    branch.setType(Term.Type.or);
                    branch.setTerms(restricted.getTerms());
                    combined.getTerms().add(branch);
                    return combined;
                });
    }
}
