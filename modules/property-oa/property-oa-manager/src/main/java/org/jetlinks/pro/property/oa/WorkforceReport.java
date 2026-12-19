package org.jetlinks.pro.property.oa;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.OfficeAccess.*;

/** 租户内可见项目按人汇总，打卡进度不等同于正常考勤率。 */
public record WorkforceReport(String day, int active, int scheduled, int punched) {
    private enum Progress { ACTIVE, SCHEDULED, PUNCHED }

    // 同一账号在多个公司任职只计一次。未绑定账号的员工以公司和档案 ID 区分。
    private record Person(String company, String id) {
        static Person of(Company company, Staff staff) {
            return present(staff.userId()) ? new Person(null, staff.userId()) : new Person(company.id(), staff.id());
        }
    }

    static Mono<WorkforceReport> read(OfficeStore store, Actor actor, LocalDateTime now) {
        actor.check(actor.can("reports"));
        String day = now.toLocalDate().toString();
        return store.list(actor.directory(), "company", Company.class)
            .filter(company -> company.projects().stream().anyMatch(actor::sees))
            .concatMap(company -> people(store, new Context(actor, company), now))
            .collect(HashMap<Person, Progress>::new, (all, entry) ->
                all.merge(entry.getKey(), entry.getValue(), (a, b) -> a.compareTo(b) > 0 ? a : b))
            .map(all -> {
                int scheduled = 0, punched = 0;
                for (var state : all.values()) {
                    if (state != Progress.ACTIVE) scheduled++;
                    if (state == Progress.PUNCHED) punched++;
                }
                return new WorkforceReport(day, all.size(), scheduled, punched);
            });
    }

    private static Flux<Map.Entry<Person, Progress>> people(OfficeStore store, Context c, LocalDateTime now) {
        String day = now.toLocalDate().toString();
        return store.list(c.scope(), "staff", Staff.class)
            .filter(s -> s.active(day) && s.projects().stream().anyMatch(c::sees))
            .collectMap(Staff::id)
            .flatMapMany(staff -> {
                if (staff.isEmpty()) return Flux.empty();
                var duties = TeamCalendar.duties(store, c.scope(), day, day)
                    .filter(d -> c.sees(d.project()) && staff.containsKey(d.employee())
                        && staff.get(d.employee()).projects().contains(d.project()))
                    .collectMap(Duty::employee);
                return duties.flatMapMany(shifts -> approvedLeaves(store, c, shifts)
                    .flatMapMany(leaves -> Flux.fromIterable(staff.values()).map(s -> {
                        Duty duty = shifts.get(s.id());
                        var spans = List.copyOf(leaves.getOrDefault(s.id(), List.of()));
                        return Map.entry(Person.of(c.company(), s), progress(duty, spans, now));
                    })));
            });
    }

    private static Mono<Map<String, Collection<Attendance.Span>>> approvedLeaves(
        OfficeStore store, Context c, Map<String, Duty> shifts) {
        if (shifts.isEmpty()) return Mono.just(Map.of());
        return store.list(c.scope(), "ticket", Ticket.class)
            .filter(t -> "approved".equals(t.status()) && "leave".equals(t.flow().kind())
                && shifts.containsKey(t.employee()) && shifts.get(t.employee()).project().equals(t.project()))
            .collectMultimap(Ticket::employee, t -> Attendance.leave(t.values()));
    }

    private static Progress progress(Duty duty, List<Attendance.Span> leaves, LocalDateTime now) {
        if (duty == null || (!leaves.isEmpty() && "leave".equals(Attendance.calculate(duty, leaves, now).inStatus()))) {
            return Progress.ACTIVE;
        }
        return present(duty.actualIn()) || present(duty.actualOut()) ? Progress.PUNCHED : Progress.SCHEDULED;
    }
}
