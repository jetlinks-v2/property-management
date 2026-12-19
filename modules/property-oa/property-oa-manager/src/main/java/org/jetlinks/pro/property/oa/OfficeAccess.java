package org.jetlinks.pro.property.oa;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.core.command.CommandSupport;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.property.base.command.QueryPropertyEmployeePageCommand;
import org.jetlinks.pro.property.base.command.QueryPropertyProjectOptionsCommand;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.jetlinks.pro.property.oa.OfficeStore.Scope;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.util.*;

import static org.jetlinks.pro.property.oa.Office.*;

@Component
@RequiredArgsConstructor
class OfficeAccess {
    private final OfficeStore store;
    static AccessDenyException denied() { return new AccessDenyException.NoStackTrace(); }
    record Actor(String tenant, Authentication auth, List<PropertyProjectInfo> projects) {
        String user() { return org.jetlinks.pro.property.base.user.PropertyPerson.id(auth); }
        boolean can(String action) { return auth.hasPermission("property-oa", action); }
        boolean sees(String project) { return projects.stream().anyMatch(p -> p.id().equals(project)); }
        void check(boolean allowed) { if (!allowed) throw denied(); }
        Scope directory() { return new Scope(tenant, "_directory"); }
    }
    record Context(Actor actor, Company company) {
        Scope scope() { return new Scope(actor.tenant(), company.id()); }
        boolean sees(String project) { return actor.sees(project) && company.projects().contains(project); }
        boolean entire() { return company.projects().stream().allMatch(actor::sees); }
        Mono<Void> write(List<String> projects) {
            actor.check(projects != null && !projects.isEmpty() && projects.stream().allMatch(this::sees));
            return writable(projects);
        }
    }
    static Mono<Void> writable(List<String> projects) {
        return Flux.fromIterable(projects).distinct().concatMap(project ->
            AssetsHolder.assertPermission(AssetType.of("space"), project, CrudAssetPermission.save)).then();
    }
    private Mono<CommandSupport> support(String service) {
        return CommandSupportManagerProviders.getCommandSupport(service).switchIfEmpty(Mono.error(denied()));
    }
    Mono<Actor> actor() {
        return Mono.zip(PropertyPartition.current(), Authentication.currentReactive(),
            support(QueryPropertyProjectOptionsCommand.SERVICE_ID)
                .flatMapMany(s -> s.execute(new QueryPropertyProjectOptionsCommand())).collectList())
            .map(t -> new Actor(t.getT1(), t.getT2(), t.getT3())).switchIfEmpty(Mono.error(denied()));
    }
    Mono<Context> context(String company) {
        return actor().flatMap(a -> store.get(a.directory(), "company", text(company), Company.class)
            .filter(c -> c.projects().stream().anyMatch(a::sees)).map(c -> new Context(a,c)))
            .switchIfEmpty(Mono.error(denied()));
    }
    record Login(String id, String name) {}
    // 审批绑定使用平台人员 ID。
    Flux<Login> accounts(String project, String keyword, String userId) {
        var query = QueryParamEntity.newQuery();
        if (present(userId)) query.where("id", userId);
        else if (present(keyword)) query.like("name", "%" + text(keyword) + "%");
        var param = query.getParam();
        param.setPageSize(100);
        var cmd = new QueryPropertyEmployeePageCommand();
        cmd.setProjectId(project);
        cmd.setQuery(param);
        return support(QueryPropertyEmployeePageCommand.SERVICE_ID).flatMap(s -> s.execute(cmd))
            .flatMapIterable(page -> page.getData()).map(p -> new Login(p.id(), p.name()));
    }
}
