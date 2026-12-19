package org.jetlinks.pro.property.oa;

import java.time.LocalDate;
import java.util.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import static org.jetlinks.pro.property.oa.Office.*;

/** 按生效日保留成员与考勤规则，同一天的多次修改只保留最后一次。 */
record TeamCalendar(String day, Team team, Map<String,Shift> shifts) {
    static Mono<Team> save(OfficeStore store, OfficeStore.Scope scope, Team input, Map<String,Staff> staff,
                           Map<String,Shift> shifts, List<Team> teams) {
        String project = text(input.project());
        String name = text(input.name());
        require(name.length() <= 25 && input.members() != null && !input.members().isEmpty(),"required");
        require(input.members().stream().distinct().count() == input.members().size(),"duplicate");
        for (String key : input.members()) {
            var person = staff.get(text(key));
            require(person != null && person.id().equals(key) && person.active(today()) && person.projects().contains(project),"inactive");
        }
        var policy = input.policy();
        if (policy != null) policy.validate(shifts.keySet());
        if (policy == null || "roster".equals(policy.mode())) require(shifts.containsKey(text(input.shift())),"missing");
        var old = teams.stream().filter(t -> t.id().equals(input.id())).findFirst().orElse(null);
        require(!present(input.id()) || old != null && old.project().equals(project),"missing");
        require(old == null || old.fallback() == input.fallback() && Objects.equals(old.updated(),input.updated()),"stale");
        require(old == null || old.policy() == null || policy != null,"stale");
        var selected = new LinkedHashSet<>(input.members());
        long now = System.currentTimeMillis();
        var next = new Team(old == null ? id() : old.id(),name,project,input.members(),input.shift(),policy,now,input.fallback());
        List<Team> changed = new ArrayList<>();
        for (Team t : teams) {
            if (!project.equals(t.project())) continue;
            if (t == old) continue;
            require(!name.equals(t.name()) && !(next.fallback() && t.fallback()),"duplicate");
            var remaining = t.members().stream().filter(k -> !selected.contains(k)).toList();
            if (remaining.size() != t.members().size()) {
                require(policy != null,"duplicate");
                changed.add(t.withMembers(remaining,now));
            }
        }
        if (next.fallback()) {
            var assigned = new HashSet<String>();
            teams.stream().filter(t -> project.equals(t.project()) && !t.fallback()).forEach(t -> assigned.addAll(t.members()));
            require(staff.values().stream().filter(e -> e.projects().contains(project) && e.active(today()))
                .allMatch(e -> assigned.contains(e.id()) || selected.contains(e.id())),"required");
            // 待入职员工不在选择器中，保留默认组归属，实际考勤从入职日开始。
            staff.values().stream().filter(e -> e.projects().contains(project) && !e.deleted() && !assigned.contains(e.id()))
                .map(Staff::id).forEach(selected::add);
            next = next.withMembers(List.copyOf(selected),now);
        } else if (old != null) {
            // 移出成员时，若默认组已配置，同步写入它的成员快照。
            teams.stream().filter(t -> t.fallback() && project.equals(t.project())).findFirst().ifPresent(t -> {
                var ids = new LinkedHashSet<>(t.members());
                ids.removeAll(selected);
                old.members().stream().filter(k -> !selected.contains(k)).forEach(ids::add);
                if (!ids.equals(new HashSet<>(t.members()))) {
                    changed.removeIf(row -> row.id().equals(t.id()));
                    changed.add(t.withMembers(List.copyOf(ids),now));
                }
            });
        }
        changed.add(next);
        return persist(store,scope,teams,changed,shifts).thenReturn(next);
    }

    // 花名册批量保存时只核对本次变更的员工，移出原项目后不再按原项目规则排班。
    static Mono<Void> syncStaff(OfficeStore store, OfficeStore.Scope scope, List<Staff> saved) {
        return store.list(scope,"team",Team.class).collectList().flatMap(teams -> {
            var assigned = new HashMap<String,Set<String>>();
            teams.stream().filter(t -> !t.fallback()).forEach(t ->
                assigned.computeIfAbsent(t.project(),k -> new HashSet<>()).addAll(t.members()));
            List<Team> changed = new ArrayList<>();
            for (var t : teams) {
                var ids = new LinkedHashSet<>(t.members());
                for (var e : saved) {
                    if (!e.projects().contains(t.project())) ids.remove(e.id());
                    else if (t.fallback() && !assigned.getOrDefault(t.project(),Set.of()).contains(e.id())) ids.add(e.id());
                }
                if (!ids.equals(new HashSet<>(t.members()))) changed.add(t.withMembers(List.copyOf(ids),System.currentTimeMillis()));
            }
            if (changed.isEmpty()) return Mono.empty();
            return store.list(scope,"shift",Shift.class).collectMap(Shift::id)
                .flatMap(shifts -> persist(store,scope,teams,changed,shifts));
        });
    }

    private static Set<String> shiftIds(Team t) {
        if (!automatic(t)) return Set.of(t.shift());
        var ids = new HashSet<>(t.policy().week());
        ids.remove("");
        t.policy().dates().stream().filter(e -> "must".equals(e.kind())).forEach(e -> ids.add(e.shift()));
        return ids;
    }

    // 仅刷新引用该班次的考勤组生效日快照，历史考勤和已经落库的个人排班保持原样。
    static Mono<Void> refreshShift(OfficeStore store, OfficeStore.Scope scope, String id, Map<String,Shift> shifts) {
        return store.list(scope,"team",Team.class).filter(t -> shiftIds(t).contains(id)).collectList()
            .flatMap(teams -> persist(store,scope,teams,teams,shifts));
    }

    private static Mono<Void> persist(OfficeStore store, OfficeStore.Scope scope, List<Team> teams,
                                      List<Team> changed, Map<String,Shift> shifts) {
        var result = new HashMap<String,Team>();
        teams.forEach(t -> result.put(t.id(),t));
        changed.forEach(t -> result.put(t.id(),t));
        // 员工可跨项目服务，但只有一个项目可生成自动班次，其他项目使用个人排班。
        var automaticMembers = new HashSet<String>();
        result.values().stream().filter(TeamCalendar::automatic).forEach(t ->
            require(t.members().stream().allMatch(automaticMembers::add),"other_project"));
        var restricted = new HashMap<String,List<Shift>>();
        for (var team : changed) {
            var list = shiftIds(team).stream().map(shifts::get).filter(Objects::nonNull)
                .filter(s -> present(s.org())).toList();
            if (!list.isEmpty()) team.members().forEach(key ->
                restricted.computeIfAbsent(key,k -> new ArrayList<>()).addAll(list));
        }
        var check = restricted.isEmpty() ? Mono.<Void>empty() : store.list(scope,"staff",Staff.class)
            .filter(e -> !e.deleted() && restricted.containsKey(e.id()))
            .doOnNext(e -> restricted.get(e.id()).forEach(s -> s.checkDepartment(e))).then();
        // 公司锁内按顺序保存原组和目标组；任意一项失败均由外层事务回滚。
        return check.thenMany(Flux.fromIterable(changed)).concatMap(t -> {
            var put = store.put(scope,"team",t.id(),t);
            if (t.policy() == null) return put.then();
            // 日历只需要用到的班次，不复制公司全部班次及打卡位置、网络配置。
            var p = t.policy();
            var used = new HashMap<String,Shift>();
            if (automatic(t)) {
                shiftIds(t).forEach(key -> used.put(key,shifts.get(key)));
            }
            var rules = new TeamPolicy(p.mode(),p.week(),p.holiday(),p.dates(),List.of(),List.of(),
                p.late(),p.early(),p.cut(),0,0);
            var snapshot = new Team(t.id(),t.name(),t.project(),t.members(),t.shift(),rules,t.updated(),t.fallback());
            var version = new TeamCalendar(today(),snapshot,used);
            return put.then(store.put(scope,"team-day",t.id()+"/"+version.day(),version)).then();
        }).then();
    }

    private static boolean automatic(Team team) {
        return team.policy() != null && !"roster".equals(team.policy().mode());
    }

    // 查询窗口内只保留每组每天适用的版本，避免逐员工、逐日查询数据库。
    static Flux<Duty> duties(OfficeStore store, OfficeStore.Scope scope, String from, String to) {
        return slots(store,scope,from,to,null).filter(d -> !rest(d));
    }

    // 个人休息覆盖固定班，先合并日历再过滤，休息不参与考勤、请假时长或巡更。
    static final Shift REST = new Shift("__oa_rest__","休息",null,null,0,0);
    static boolean rest(Duty duty) { return REST.id().equals(duty.shift().id()); }

    static Flux<Duty> slots(OfficeStore store, OfficeStore.Scope scope, String from, String to, String restProject) {
        return slots(store,scope,from,to,restProject,null);
    }

    // 员工端只展开本人的自动排班；其他小区的个人排班仍会覆盖该员工同日的自动班。
    static Flux<Duty> personal(OfficeStore store, OfficeStore.Scope scope, String from, String to, String employee) {
        return slots(store,scope,from,to,null,employee).filter(d -> !rest(d));
    }

    private static Flux<Duty> slots(OfficeStore store, OfficeStore.Scope scope, String from, String to,
                                    String restProject, String employee) {
        var first = date(from);
        var last = date(to);
        return store.list(scope,"team-day",TeamCalendar.class).filter(v -> v.day.compareTo(to) <= 0)
            .collect(() -> new HashMap<String,TreeMap<String,TeamCalendar>>(), (versions,v) -> {
                String key = v.day.compareTo(from) < 0 ? from : v.day;
                versions.computeIfAbsent(v.team.id(),k -> new TreeMap<>()).merge(key,v,
                    (a,b) -> a.day.compareTo(b.day) > 0 ? a : b);
            }).flatMapMany(versions -> {
                var manual = store.duties(scope,from,to).filter(d -> employee == null || employee.equals(d.employee()));
                if (versions.isEmpty()) return manual;
                return manual.collectMap(Duty::key).flatMapMany(days -> {
                    for (var day = first; !day.isAfter(last); day = day.plusDays(1)) {
                        for (var history : versions.values()) {
                            var entry = history.floorEntry(day.toString());
                            if (entry != null) entry.getValue().append(day,days,restProject,employee);
                        }
                    }
                    return Flux.fromIterable(days.values());
                });
            });
    }

    private void append(LocalDate date, Map<String,Duty> days, String restProject, String employee) {
        if (employee != null && !team.members().contains(employee)) return;
        var shift = team.policy().resolve(date,shifts);
        if (shift == null) {
            if (!automatic(team) || !team.project().equals(restProject)) return;
            shift = REST;
        }
        for (var key : employee == null ? team.members() : List.of(employee)) {
            var duty = new Duty(key,team.project(),date.toString(),shift,null,null,null,null);
            // 手动排班和已打卡记录保留原班次与原始打卡时间。
            days.putIfAbsent(duty.key(),duty);
        }
    }
}
