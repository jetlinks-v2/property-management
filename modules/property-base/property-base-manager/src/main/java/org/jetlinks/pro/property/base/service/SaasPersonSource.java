package org.jetlinks.pro.property.base.service;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.core.command.AbstractCommand;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.property.base.user.PropertyEmployeeInfo;
import org.jetlinks.sdk.server.commons.cmd.QueryListCommand;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.*;

/** 仅通过平台人员命令读取在职人员和绑定账号，沿用调用者的资产上下文。 */
@Component
public class SaasPersonSource {
    static final String INTERNAL = "builtin:employee";

    @Getter @Setter
    public static class Reference {
        private String id;
    }

    @Getter @Setter
    public static class Account extends Reference {
        private Byte status;
        private String username;
    }

    @Getter @Setter
    public static class Detail extends Reference {
        private String name;
        private String telephone;
        private Boolean departed;
        private List<Reference> organizations;
        private List<Reference> types;
        private List<Account> accounts;
    }

    static class DetailCommand extends AbstractCommand<Mono<Detail>, DetailCommand> {
        DetailCommand(String id) { with("personId", id); }
        @Override public String getCommandId() { return "getPersonDetail"; }
    }

    public Flux<PropertyEmployeeInfo> employees(Set<String> organizations, Collection<String> ids) {
        if (organizations.isEmpty()) return Flux.empty();
        return CommandSupportManagerProviders.getCommandSupport("authService:person")
                .switchIfEmpty(Mono.error(SaasUserSource.invalid()))
                .flatMapMany(support -> {
                    var query = QueryParamEntity.newQuery().where("departed", false)
                            .and("id", "person-organization", List.copyOf(organizations))
                            .when(!ids.isEmpty(), q -> q.in("id", ids))
                            .orderByAsc("id").noPaging().getParam();
                    var command = QueryListCommand.of(Reference.class);
                    command.withQueryParam(query);
                    return support.execute(command).map(Reference::getId)
                            .filter(id -> ids.isEmpty() || ids.contains(id))
                            .distinct().take(20_001).collectList().flatMapMany(keys -> {
                                if (keys.size() > 20_000) return Flux.error(ArchiveScope.error("too_many", 400));
                                return Flux.fromIterable(keys).flatMapSequential(id ->
                                        support.execute(new DetailCommand(id))
                                                .filter(row -> id.equals(row.getId()))
                                                .flatMap(row -> Mono.justOrEmpty(employee(row, organizations))), 4, 1);
                            });
                });
    }

    static Optional<PropertyEmployeeInfo> employee(Detail row, Set<String> organizations) {
        if (!Boolean.FALSE.equals(row.getDeparted()) || row.getTypes() == null
                || row.getTypes().stream().noneMatch(type -> INTERNAL.equals(type.getId()))
                || row.getOrganizations() == null || row.getAccounts() == null) return Optional.empty();
        var direct = row.getOrganizations().stream().map(Reference::getId)
                .filter(organizations::contains).distinct().sorted().toList();
        var active = row.getAccounts().stream().filter(a -> Byte.valueOf((byte) 1).equals(a.getStatus()))
                .filter(a -> a.getId() != null && !a.getId().isBlank())
                .sorted(Comparator.comparing(Account::getId)).toList();
        if (direct.isEmpty() || active.isEmpty()) return Optional.empty();
        return Optional.of(new PropertyEmployeeInfo(row.getId(), row.getName(), row.getTelephone(),
                direct, active.get(0).getUsername(), active.stream().map(Account::getId).distinct().toList()));
    }
}
