package org.jetlinks.pro.property.oa;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.time.*;
import java.util.*;
import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.OfficeAccess.*;
import static org.jetlinks.pro.property.oa.Attendance.*;

@Service
@RequiredArgsConstructor
public class OfficeSchedule {
    private final OfficeStore store;
    private final OfficeDirectory directory;
    private final OfficeAccess access;
    private final OfficeNotifications events;

    @Transactional
    public Mono<Shift> shift(String company, Shift input) {
        return access.context(company).flatMap(c -> c.write(c.company().projects()).then(store.lock(c.scope()))
            .then(store.list(c.scope(),"shift",Shift.class).collectMap(Shift::id))
            .flatMap(shifts -> {
                var old = shifts.get(present(input.id()) ? text(input.id()) : null);
                var shift = ShiftRules.normalize(input,old);
                require(shifts.values().stream().noneMatch(s -> !s.id().equals(shift.id())
                    && s.name().equals(shift.name())),"shift_name");
                shifts.put(shift.id(),shift);
                return store.put(c.scope(),"shift",shift.id(),shift)
                    .then(old == null ? Mono.empty() : TeamCalendar.refreshShift(store,c.scope(),shift.id(),shifts))
                    .thenReturn(shift);
            }));
    }

    @Transactional
    public Mono<List<Shift>> importShifts(String company, List<Shift> rows) {
        require(rows != null && !rows.isEmpty() && rows.size() <= 1000,"required");
        return access.context(company).flatMap(c -> c.write(c.company().projects()).then(store.lock(c.scope()))
            .then(store.list(c.scope(),"shift",Shift.class).collectList())
            .flatMapMany(existing -> Flux.fromIterable(ShiftRules.additions(rows,existing)))
            .concatMap(s -> store.put(c.scope(),"shift",s.id(),s)).collectList());
    }

    @Transactional
    public Mono<Team> team(String company, Team input) {
        return access.context(company).flatMap(c -> c.write(List.of(text(input.project()))).then(store.lock(c.scope()))
            .then(Mono.zip(directory.staff(c).collectMap(Staff::id),
                store.list(c.scope(),"shift",Shift.class).collectMap(Shift::id),
                store.list(c.scope(),"team",Team.class).collectList()))
            .flatMap(data -> TeamCalendar.save(store,c.scope(),input,data.getT1(),data.getT2(),data.getT3())));
    }
    Mono<Duty> duty(Context c, String employee, String day) {
        return directory.person(c,text(employee)).filter(e -> e.active(date(day).toString()))
            .flatMap(e -> TeamCalendar.duties(store,c.scope(),day,day)
                .filter(d -> employee.equals(d.employee()) && e.projects().contains(d.project()) && c.sees(d.project()))
                .singleOrEmpty()).switchIfEmpty(Mono.error(error("no_duty")));
    }
    public Mono<List<Duty>> week(String company, String project, String from) {
        String to = date(from).plusDays(6).toString();
        return access.context(company).flatMap(c -> {
            c.actor().check(c.sees(project) && c.actor().can("schedule"));
            return directory.staff(c).filter(e -> e.projects().contains(project) && e.active(today()))
                .collectMap(Staff::id).flatMapMany(people -> TeamCalendar.slots(store,c.scope(),from,to,project)
                    .filter(d -> project.equals(d.project()) && people.containsKey(d.employee())
                        && people.get(d.employee()).active(d.day()))).collectList();
        });
    }

    public Mono<List<Revision>> preview(String company, List<Plan> plans) {
        return access.context(company).flatMap(c -> c.write(RosterBatch.projects(plans))
            .then(RosterBatch.check(store,c.scope(),plans,true))
            .map(rows -> rows.stream().map(RosterBatch.Checked::revision).toList()));
    }

    @Transactional
    public Mono<Integer> confirm(String company, List<Revision> preview) {
        require(preview != null && !preview.isEmpty() && preview.size() <= RosterBatch.LIMIT
            && preview.stream().noneMatch(Objects::isNull),"required");
        var plans = preview.stream().map(Revision::plan).toList();
        return access.context(company).flatMap(c -> c.write(RosterBatch.projects(plans)).then(store.lock(c.scope()))
            .then(RosterBatch.check(store,c.scope(),plans,true))
            .doOnNext(current -> require(current.stream().map(RosterBatch.Checked::revision).toList().equals(preview),"stale"))
            .flatMapMany(Flux::fromIterable).concatMap(row -> persist(c,row,false,null)).then(Mono.just(plans.size())));
    }

    @Transactional
    public Mono<List<Duty>> plan(String company, List<Plan> plans) {
        var projects = RosterBatch.projects(plans);
        return access.context(company).flatMap(c -> c.write(projects).then(store.lock(c.scope()))
            .then(RosterBatch.check(store,c.scope(),plans,false))
            .flatMapMany(Flux::fromIterable).concatMap(row -> persist(c,row,false,null)).collectList());
    }

    public Mono<List<Adjustment>> adjustments(String company, String project) {
        return access.context(company).flatMap(c -> {
            c.actor().check(c.actor().can("schedule") && c.sees(project));
            return AdjustmentHistory.list(store,c,project);
        });
    }

    @Transactional
    public Mono<Duty> adjust(String company, AdjustmentRequest request) {
        require(request != null && request.plan() != null,"required");
        Plan p = request.plan();
        require(present(p.reason()) && p.reason().length() <= 200,"required");
        return access.context(company).flatMap(c -> c.write(List.of(text(p.project())))
            .then(store.lock(c.scope()))
            .then(RosterBatch.check(store,c.scope(),List.of(p),true))
            .flatMap(rows -> {
                require(rows.size() == 1 && Objects.equals(rows.get(0).revision().before(),request.before()),"stale");
                return persist(c,rows.get(0),true,null);
            }));
    }

    Mono<Duty> approvedShift(Context c, Ticket ticket) {
        var plan = new Plan(ticket.employee(),ticket.project(),ticket.values().get("day"),
            ticket.values().get("shift"),ticket.number());
        return RosterBatch.check(store,c.scope(),List.of(plan),false)
            .flatMap(rows -> persist(c,rows.get(0),true,ticket));
    }

    private Mono<Duty> persist(Context c, RosterBatch.Checked checked, boolean adjustment, Ticket approval) {
        var row = checked.revision();
        var p = row.plan();
        var next = new Duty(p.employee(),p.project(),p.day(),row.after(),null,null,null,null);
        boolean changed = adjustment || row.before() != null;
        var details = changed ? AdjustmentHistory.snapshot(checked.employee(),c.actor().auth().getUser().getName(),
            approval, p.reason()) : null;
        return store.put(c.scope(),"duty",next.key(),next)
            .flatMap(saved -> log(c,next,changed ? "adjust" : "plan",
                row.before() == null ? "" : row.before().name(),row.after().name(),p.reason(),details)
                .then(events.afterCommit(c,p.project(),"schedule",next.key())).thenReturn(saved));
    }
    private Mono<Change> log(Context c, Duty d, String action, String before, String after, String note, AdjustmentInfo info) {
        var item = new Change(id(),d.project(),d.employee(),d.day(),action,before,after,note,
            c.actor().user(),System.currentTimeMillis(),info);
        return store.put(c.scope(),"change",item.id(),item);
    }
    // 两次打卡同一事务保存，第二次校验失败时连同首次打卡和操作日志一并回滚。
    @Transactional
    public Mono<Duty> register(String company, PunchBook.Entry input) {
        return access.context(company).flatMap(c -> c.write(List.of(text(input.project()))).then(store.lock(c.scope()))
            .then(duty(c,input.employee(),input.day())).flatMap(d -> {
                PunchBook.validate(d,input);
                return store.list(c.scope(),"ticket",Ticket.class)
                    .filter(t -> t.pending() || "approved".equals(t.status()))
                    .filter(t -> PunchBook.related(d,t))
                    .next().flatMap(t -> Mono.<Void>error(error("leave".equals(t.flow().kind()) ? "overlap" : "duplicate")))
                    .then(Mono.defer(() -> present(input.inAt()) ? record(c,d,
                        new Punch(d.employee(),d.day(),"in",input.inAt(),"登记打卡"),false) : Mono.just(d)))
                    .flatMap(first -> present(input.outAt()) ? record(c,first,
                        new Punch(d.employee(),d.day(),"out",input.outAt(),"登记打卡"),false) : Mono.just(first));
            }));
    }

    @Transactional
    public Mono<Duty> punch(String company, Punch input) {
        return access.context(company).flatMap(c -> store.lock(c.scope())
            .then(duty(c,input.employee(),input.day())).flatMap(d -> c.write(List.of(d.project()))
                .then(record(c,d,input,false))));
    }
    Mono<Duty> record(Context c, Duty d, Punch input, boolean correction) {
        var updated = Attendance.punch(d,input.side(),input.at(),correction);
        return store.put(c.scope(),"duty",d.key(),updated).flatMap(saved ->
            log(c,d,(correction ? "correct-" : "punch-")+input.side(),
                "in".equals(input.side()) ? d.actualIn() : d.actualOut(),input.at(),input.note(),null).thenReturn(saved));
    }

    Flux<Result> records(Context c, String project, String from, String to) {
        require(!date(to).isBefore(date(from)) && !date(to).isAfter(date(from).plusDays(92)),"time");
        c.actor().check(c.sees(project));
        boolean admin = c.actor().can("schedule") || c.actor().can("reports");
        return directory.staff(c).filter(e -> admin || c.actor().user().equals(e.userId()))
            .collectMap(Staff::id).flatMapMany(people ->
                store.list(c.scope(),"ticket",Ticket.class)
                    .filter(t -> project.equals(t.project()) && "approved".equals(t.status()) && "leave".equals(t.flow().kind()))
                    .collectMultimap(Ticket::employee, t -> leave(t.values())).flatMapMany(leaves ->
                        TeamCalendar.duties(store,c.scope(),from,to).filter(d -> d.project().equals(project)
                            && people.containsKey(d.employee()) && people.get(d.employee()).active(d.day()))
                        .map(d -> calculate(d,List.copyOf(leaves.getOrDefault(d.employee(),List.of())),LocalDateTime.now(ZONE)))
                        .sort(Comparator.comparing(r -> r.duty().day()))));
    }
}
