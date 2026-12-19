package org.jetlinks.pro.property.oa;

import java.time.LocalDateTime;
import java.util.*;
import reactor.core.publisher.Mono;
import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.OfficeAccess.Context;
import static org.jetlinks.pro.property.oa.Attendance.*;

/** 按开班日计算打卡流水和考勤异常，复用同一份班次、审批及权限数据。 */
public final class PunchBook {
    private PunchBook() {}
    public record Entry(String project, String employee, String day, String shift, String inAt, String outAt) {}
    public record Line(Result result, String groupName, String mode, String rawIn, String rawOut,
                       boolean pending, List<Ticket> linked, List<Change> changes) {}

    static boolean recorded(Line line) {
        var duty = line.result().duty();
        return present(duty.actualIn()) || present(duty.actualOut()) || line.result().leaveMinutes() > 0 || line.pending();
    }

    static final Set<String> ISSUES = Set.of("missing","late","early","absent");

    // 未打过卡的班次也可能缺卡或旷工，已补卡的班次需要保留核实记录。
    static boolean exception(Line line) {
        var result = line.result();
        return line.pending() || present(result.duty().correctedIn()) || present(result.duty().correctedOut())
            || ISSUES.contains(result.inStatus()) || ISSUES.contains(result.outStatus());
    }

    static Mono<List<Line>> list(OfficeStore store, Context c, String project, String from, String to,
                                 java.util.function.Predicate<Line> include) {
        c.actor().check(c.sees(project));
        require(!date(to).isBefore(date(from)) && !date(to).isAfter(date(from).plusDays(365)),"time");
        var now = LocalDateTime.now(ZONE);
        var last = now.toLocalDate().toString();
        if (from.compareTo(last) > 0) return Mono.just(List.of());
        boolean manager = c.actor().can("schedule") || c.actor().can("reports");
        var changes = c.actor().can("schedule") ? store.list(c.scope(),"change",Change.class)
            .filter(v -> project.equals(v.project()) && v.day().compareTo(from) >= 0 && v.day().compareTo(to) <= 0)
            .collectMultimap(v -> v.employee()+"/"+v.day()) : Mono.just(Map.<String,Collection<Change>>of());
        return Mono.zip(
            store.list(c.scope(),"staff",Staff.class)
                .filter(e -> e.projects().contains(project) && (manager || c.actor().user().equals(e.userId())))
                .collectMap(Staff::id),
            store.list(c.scope(),"team",Team.class).filter(g -> project.equals(g.project()))
                .collect(() -> new HashMap<String,Team>(),(map,g) -> g.members().forEach(id -> map.put(id,g))),
            store.list(c.scope(),"ticket",Ticket.class).filter(t -> project.equals(t.project()) &&
                (t.pending() && "correct".equals(t.flow().kind()) || "approved".equals(t.status())
                    && Set.of("correct","leave").contains(t.flow().kind()))).collectMultimap(Ticket::employee),changes)
            .flatMapMany(data -> TeamCalendar.duties(store,c.scope(),from,to.compareTo(last) > 0 ? last : to)
                .filter(d -> project.equals(d.project()) && data.getT1().containsKey(d.employee())
                    && data.getT1().get(d.employee()).active(d.day()))
                .map(d -> line(c,d,data.getT2().get(d.employee()),data.getT3().getOrDefault(d.employee(),List.of()),
                    data.getT4().getOrDefault(d.key(),List.of()),now))
                .filter(include))
            .sort(Comparator.comparing((Line l) -> l.result().duty().day()).reversed()
                .thenComparing(l -> l.result().duty().employee())).collectList();
    }

    static boolean related(Duty d, Ticket t) {
        if (!d.employee().equals(t.employee()) || !d.project().equals(t.project())) return false;
        if ("correct".equals(t.flow().kind())) return d.day().equals(t.values().get("day"));
        return "leave".equals(t.flow().kind()) && "approved".equals(t.status()) && window(d).overlaps(leave(t.values()));
    }

    private static Line line(Context c, Duty d, Team team, Collection<Ticket> tickets, Collection<Change> changes, LocalDateTime now) {
        var matching = tickets.stream().filter(t -> related(d,t)).toList();
        var leaves = matching.stream().filter(t -> "leave".equals(t.flow().kind())).map(t -> leave(t.values())).toList();
        var result = calculate(d,leaves,now);
        var original = !present(d.correctedIn()) && !present(d.correctedOut()) ? result :
            calculate(new Duty(d.employee(),d.project(),d.day(),d.shift(),d.inAt(),d.outAt(),null,null),leaves,now);
        var linked = matching.stream().filter(t -> c.actor().can("all") || t.seenBy(c.actor().user()))
            .sorted(Comparator.comparingLong(Ticket::created).reversed()).toList();
        var mode = team == null || team.policy() == null ? "roster" : team.policy().mode();
        return new Line(result,team == null ? "其他人员" : team.name(),mode,original.inStatus(),original.outStatus(),
            matching.stream().anyMatch(Ticket::pending),linked,
            changes.stream().sorted(Comparator.comparingLong(Change::at)).toList());
    }

    static void validate(Duty duty, Entry entry) {
        require(duty.project().equals(entry.project()) && duty.shift().id().equals(entry.shift()),"stale");
        require(!date(duty.day()).isAfter(date(today())) && (present(entry.inAt()) || present(entry.outAt())),"time");
        require(!present(duty.actualIn()) && !present(duty.actualOut()),"duplicate");
        boolean overnight = window(duty).end().toLocalDate().isAfter(date(duty.day()));
        if ("flex".equals(duty.shift().id())) return;
        if (present(entry.inAt())) require(time(entry.inAt()).toLocalDate().equals(date(duty.day())),"time");
        if (present(entry.outAt())) require(time(entry.outAt()).toLocalDate().equals(date(duty.day()).plusDays(overnight ? 1 : 0)),"time");
    }
}
