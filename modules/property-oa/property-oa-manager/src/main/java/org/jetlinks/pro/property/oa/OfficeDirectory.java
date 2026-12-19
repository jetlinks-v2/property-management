package org.jetlinks.pro.property.oa;

import lombok.RequiredArgsConstructor;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.*;
import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.OfficeAccess.*;

@Service
@RequiredArgsConstructor
public class OfficeDirectory {
    private final OfficeStore store;
    private final OfficeAccess access;
    public record Directory(String user, List<PropertyProjectInfo> projects, List<Company> companies,
                            List<String> actions, List<String> managed) {}

    Mono<Directory> directory() {
        return access.actor().flatMap(a -> store.list(a.directory(), "company", Company.class)
            .filter(c -> c.projects().stream().anyMatch(a::sees)).collectList().map(list ->
                new Directory(a.user(), a.projects(), list.stream().map(c -> new Company(c.id(), c.name(),
                    c.projects().stream().filter(a::sees).toList())).toList(),
                    List.of("staff","schedule","flow","apply","review","all","reports").stream().filter(a::can).toList(),
                    list.stream().filter(c -> c.projects().stream().allMatch(a::sees)).map(Company::id).toList())));
    }

    @Transactional
    public Mono<Company> company(Company input) {
        return access.actor().flatMap(a -> {
            require(input.projects() != null && !input.projects().isEmpty(), "required");
            a.check(input.projects().stream().allMatch(a::sees));
            var c = new Company(present(input.id()) ? text(input.id()) : id(), text(input.name()),
                input.projects().stream().distinct().toList());
            return writable(c.projects()).then(store.list(a.directory(), "company", Company.class).collectList())
                .flatMap(list -> {
                    if (present(input.id())) {
                        var old = list.stream().filter(v -> v.id().equals(input.id())).findFirst().orElseThrow(OfficeAccess::denied);
                        a.check(c.projects().containsAll(old.projects()));
                    }
                    require(list.stream().noneMatch(v -> !v.id().equals(c.id()) && v.name().equals(c.name())), "duplicate");
                    return store.put(a.directory(), "company", c.id(), c);
                });
        });
    }
    Flux<Staff> staff(Context c) { return store.list(c.scope(), "staff", Staff.class); }
    Mono<Staff> person(Context c, String employee) {
        return store.get(c.scope(), "staff", employee, Staff.class).switchIfEmpty(Mono.error(error("missing")));
    }
    Mono<Staff> mine(Context c, String project) {
        return boundStaff(c, project).switchIfEmpty(Mono.error(error("unbound")));
    }
    Mono<Staff> boundStaff(Context c, String project) {
        return staff(c).filter(e -> c.actor().user().equals(e.userId()) && e.active(today())
            && e.projects().contains(project)).singleOrEmpty();
    }
    @Transactional
    public Mono<List<Staff>> saveStaff(String company, List<Staff> rows) {
        require(rows != null && !rows.isEmpty() && rows.size() <= 500,"required");
        return access.context(company).flatMap(c -> store.lock(c.scope())
            .thenMany(Flux.fromIterable(rows).concatMap(row -> saveOne(c,row))).collectList()
            .flatMap(saved -> TeamCalendar.syncStaff(store,c.scope(),saved).thenReturn(saved)));
    }
    private Mono<Staff> saveOne(Context c, Staff row) {
        require(row.projects() != null && !row.projects().isEmpty(),"required");
        var projects = row.projects().stream().distinct().toList();
        return c.write(projects).then(staff(c).collectList()).flatMap(list -> {
            var old = list.stream().filter(e -> e.id().equals(row.id())).findFirst().orElse(null);
            require(!present(row.id()) || old != null, "missing");
            String code = text(row.code());
            require(list.stream().noneMatch(e -> !e.id().equals(row.id()) && (code.equals(e.code())
                || present(row.userId()) && row.userId().equals(e.userId()))),"duplicate");
            String joined = date(row.joined()).toString();
            String account = present(row.userId()) ? text(row.userId()) : null;
            if (old != null) {
                require(!old.deleted() && (!present(old.userId()) || old.userId().equals(account)), "inactive");
                require(old.joined().equals(joined), "inactive");
            }
            var employee = new Staff(old == null ? id() : old.id(), code, text(row.name()), row.phone(),
                row.department(), row.job(), joined, account, projects, old == null ? null : old.confirmed(),
                old == null ? null : old.departed());
            Mono<Void> verify = account == null || account.equals(c.actor().user()) ? Mono.empty() :
                access.accounts(projects.get(0), null, account).filter(a -> account.equals(a.id())).next()
                    .switchIfEmpty(Mono.error(denied())).then();
            return (old == null ? Mono.<Void>empty() : c.write(old.projects())).then(verify)
                .then(store.put(c.scope(),"staff",employee.id(),employee));
        });
    }

    Flux<Flow> versions(Context c) {
        return Flux.concat(Flux.fromIterable(Workflows.presets()),store.list(c.scope(),"flow",Flow.class));
    }
    Mono<List<Flow>> latest(Context c) {
        return versions(c).collect(java.util.stream.Collectors.toMap(Flow::id, v -> v,
            (a,b) -> a.version() > b.version() ? a : b, LinkedHashMap::new))
            .map(map -> List.copyOf(map.values()));
    }
    @Transactional
    public Mono<Flow> publish(String company, Flow draft) {
        return access.context(company).flatMap(c -> {
            c.actor().check(draft.projects() != null && draft.projects().stream().allMatch(c::sees));
            return c.write(c.company().projects()).then(store.lock(c.scope())).then(latest(c))
                .map(list -> Workflows.publish(draft,list))
                .flatMap(f -> store.put(c.scope(),"flow",f.id() + "/" + f.version(), f));
        });
    }
}
