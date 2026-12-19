package org.jetlinks.pro.property.oa;

import java.time.LocalDate;
import java.util.*;
import reactor.core.publisher.Mono;
import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.Attendance.*;
import static org.jetlinks.pro.property.oa.TeamCalendar.*;

/** 一次读取排班依赖，按整批修改后的日历检查相邻日期，结果与提交顺序无关。 */
record RosterBatch(Map<String,Staff> staff, Map<String,Shift> shifts, Map<String,TeamPolicy> policies,
                   Map<String,Duty> days, Map<String,Collection<Span>> leaves) {
    static final int LIMIT = 500;

    static List<String> projects(List<Plan> plans) {
        require(plans != null && !plans.isEmpty() && plans.size() <= LIMIT && plans.stream().noneMatch(Objects::isNull),"required");
        return plans.stream().map(p -> text(p.project())).distinct().toList();
    }

    // 员工资料仅用于服务端记录调班时的工号、部门和职位，预览接口只返回班次。
    record Checked(Revision revision, Staff employee) {}

    static Mono<List<Checked>> check(OfficeStore store, OfficeStore.Scope scope, List<Plan> plans, boolean roster) {
        var projects = projects(plans);
        require(!roster || projects.size() == 1,"required");
        var dates = plans.stream().map(p -> date(p.day())).toList();
        LocalDate from = Collections.min(dates), to = Collections.max(dates);
        require(!to.isAfter(from.plusDays(365)),"time");
        var people = new HashSet<String>();
        plans.forEach(p -> people.add(text(p.employee())));
        return Mono.zip(store.list(scope,"staff",Staff.class).filter(e -> people.contains(e.id())).collectMap(Staff::id),
            store.list(scope,"shift",Shift.class).collectMap(Shift::id),
            store.list(scope,"team",Team.class).filter(t -> t.policy() != null && "roster".equals(t.policy().mode()))
                .collect(() -> new HashMap<String,TeamPolicy>(), (map,t) -> t.members().forEach(id -> map.put(t.project()+"/"+id,t.policy()))),
            slots(store,scope,from.minusDays(1).toString(),to.plusDays(1).toString(),roster ? projects.get(0) : null)
                .filter(d -> people.contains(d.employee())).collectMap(Duty::key),
            store.list(scope,"ticket",Ticket.class).filter(t -> people.contains(t.employee()) && "leave".equals(t.flow().kind())
                && (t.pending() || "approved".equals(t.status()))).collectMultimap(Ticket::employee,t -> leave(t.values())))
            .map(data -> new RosterBatch(data.getT1(),data.getT2(),data.getT3(),data.getT4(),data.getT5()).validate(plans,roster));
    }

    private List<Checked> validate(List<Plan> plans, boolean roster) {
        Set<String> seen = new HashSet<>();
        List<Revision> result = new ArrayList<>();
        for (var p : plans) {
            var e = staff.get(p.employee());
            require(e != null && e.active(p.day()) && e.projects().contains(p.project()) && (!roster || !e.deleted()),"inactive");
            var shift = roster && REST.id().equals(p.shift()) ? REST : shifts.get(text(p.shift()));
            require(shift != null,"missing");
            shift.checkDepartment(e);
            var policy = policies.get(p.project()+"/"+e.id());
            if (policy != null && shift != REST) shift = shift.withGrace(policy.late(),policy.early());
            var next = new Duty(e.id(),p.project(),p.day(),shift,null,null,null,null);
            require(seen.add(next.key()),"duplicate");
            var old = days.put(next.key(),next);
            if (old != null) {
                require(old.project().equals(p.project()),"occupied");
                if (roster && old.shift().equals(shift)) continue;
                require(present(p.reason()) && !present(old.actualIn()) && !present(old.actualOut()),"occupied");
            }
            for (var absence : leaves.getOrDefault(e.id(),List.of())) {
                if (old != null && !rest(old)) require(!window(old).overlaps(absence),"overlap");
                if (!rest(next)) require(!window(next).overlaps(absence),"overlap");
            }
            result.add(new Revision(p,old == null ? null : old.shift(),shift));
        }
        for (var change : result) {
            var p = change.plan();
            var next = days.get(p.employee()+"/"+p.day());
            if (rest(next)) continue;
            var span = window(next);
            for (int offset : new int[]{-1,1}) {
                var other = days.get(p.employee()+"/"+date(p.day()).plusDays(offset));
                require(other == null || rest(other) || !window(other).overlaps(span),"overlap");
            }
        }
        return result.stream().map(r -> new Checked(r,staff.get(r.plan().employee()))).toList();
    }
}
