package org.jetlinks.pro.property.oa;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.id.IDGenerator;
import org.jetlinks.pro.property.oa.api.OfficeOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.*;
import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.OfficeAccess.*;

@Service
@RequiredArgsConstructor
public class OfficeApprovals implements OfficeOperations {
    private final OfficeStore store;
    private final OfficeDirectory directory;
    private final OfficeAccess access;
    private final OfficeSchedule schedule;
    private final OfficeNotifications events;

    Flux<Ticket> tickets(Context c) { return store.list(c.scope(),"ticket",Ticket.class); }
    Mono<Ticket> find(Context c, String id) {
        return store.get(c.scope(),"ticket",text(id),Ticket.class).filter(t -> c.sees(t.project()))
            .switchIfEmpty(Mono.error(denied()));
    }

    @Transactional
    public Mono<Ticket> apply(String company, Form form, boolean draft) {
        return access.context(company).flatMap(c -> store.lock(c.scope()).then(create(c,form,draft,false)));
    }
    // 代员工核实打卡，申请账号仍为实际操作人，补卡生效对象为该员工。
    @Transactional
    public Mono<Ticket> correct(String company, String employee, Form form) {
        require(form.values() != null && !present(form.id()) && present(form.note()) && form.note().length() <= 1000,"required");
        return access.context(company).flatMap(c -> {
            c.actor().check(c.actor().can("schedule") && c.actor().can("apply") && c.sees(form.project()));
            return c.write(List.of(form.project())).then(store.lock(c.scope()))
                .then(create(c,form,false,false,text(employee)));
        });
    }

    private Mono<Ticket> create(Context c, Form form, boolean draft, boolean external) {
        return create(c,form,draft,external,null);
    }
    private Mono<Ticket> create(Context c, Form form, boolean draft, boolean external, String employee) {
        c.actor().check(c.actor().can("apply") && c.sees(form.project()));
        var user = c.actor().user();
        var checkDraft = present(form.id()) ? find(c,form.id()).doOnNext(t ->
            require("draft".equals(t.status()) && user.equals(t.applicant()) && t.project().equals(form.project()),"stale"))
            .then() : Mono.<Void>empty();
        return checkDraft.then(directory.latest(c)).flatMapMany(Flux::fromIterable)
            .filter(f -> f.id().equals(form.flow()) && (external || f.version() == form.version())
                && (f.projects().isEmpty() || f.projects().contains(form.project())))
            .singleOrEmpty().switchIfEmpty(Mono.error(error("stale"))).flatMap(flow -> {
                require(Workflows.BILLS.contains(flow.kind()) == external,"warehouse");
                require(employee == null || "correct".equals(flow.kind()),"flow");
                var target = employee == null ? directory.mine(c,form.project()) :
                    directory.person(c,employee).filter(e -> e.active(today()) && e.projects().contains(form.project()))
                        .switchIfEmpty(Mono.error(error("inactive")));
                return target.flatMap(e -> {
                    var values = new LinkedHashMap<String,String>();
                    for (var field : flow.fields()) {
                        String v = form.values() == null ? null : form.values().get(field.key());
                        if (v != null) values.put(field.key(),v);
                    }
                    // 仓库原单的查询和导出字段不一定在审批表单内，只保留约定的展示字段。
                    if (external && form.values() != null) {
                        for (String key : List.of("warehouseName","materialName","goodsName","purchaseId")) {
                            String value = form.values().get(key);
                            if (present(value)) values.put(key,value);
                        }
                    }
                    var ticketId = present(form.id()) ? form.id() : id();
                    Mono<List<Step>> route = draft ? Mono.just(List.of()) :
                        validate(c,e,flow,form.project(),values).then(directory.staff(c).collectList())
                            .map(staff -> Workflows.route(flow,values,staff,form.project()));
                    return route.flatMap(steps -> {
                        var ticket = new Ticket(ticketId, "OA-" + IDGenerator.SNOW_FLAKE_STRING.generate(),
                            form.project(),e.id(),user,e.name(),flow,values,form.note(),external ? text(form.reference()) : null,
                            steps,0,draft ? "draft" : "pending",List.of(),System.currentTimeMillis());
                        return store.put(c.scope(),"ticket",ticket.id(),ticket);
                    });
                });
            });
    }

    private Mono<Void> validate(Context c, Staff e, Flow flow, String project, Map<String,String> values) {
        String kind = flow.kind();
        if ("leave".equals(kind)) {
            var span = Attendance.leave(values);
            require(span.minutes() <= 366L*24*60,"time");
            return tickets(c).filter(t -> e.id().equals(t.employee()) && "leave".equals(t.flow().kind())
                    && (t.pending() || "approved".equals(t.status())))
                .doOnNext(t -> require(!span.overlaps(Attendance.leave(t.values())),"overlap"))
                .thenMany(TeamCalendar.duties(store,c.scope(),span.start().toLocalDate().minusDays(1).toString(),
                    span.end().toLocalDate().toString()))
                .filter(d -> e.id().equals(d.employee()) && e.active(d.day()) && Attendance.window(d).overlaps(span))
                .doOnNext(d -> require(project.equals(d.project()),"other_project"))
                .collectList().doOnNext(days -> values.put("hours",Attendance.hours(span,days))).then();
        }
        if ("correct".equals(kind) || "shift".equals(kind)) {
            return schedule.duty(c,e.id(),values.get("day")).flatMap(d -> {
                c.actor().check(d.project().equals(project));
                if ("correct".equals(kind)) {
                    return validateCorrection(c,d,values,null);
                }
                return store.get(c.scope(),"shift",text(values.get("shift")),Shift.class)
                    .doOnNext(s -> s.checkDepartment(e))
                    .switchIfEmpty(Mono.error(error("missing"))).then();
            });
        }
        if ("depart".equals(kind) || "confirm".equals(kind)) e.effective(kind,values.get("effective"));
        return Mono.empty();
    }
    private static String side(Map<String,String> values) { return "上班".equals(values.get("side")) ? "in" : "out"; }

    // 申请和终审都按最新打卡与已生效请假核实，不能覆盖审批期间补传的正常打卡。
    private Mono<Void> validateCorrection(Context c, Duty duty, Map<String,String> values, String currentId) {
        var corrected = Attendance.punch(duty,side(values),values.get("at"),true);
        return tickets(c).filter(t -> PunchBook.related(duty,t) && !t.id().equals(currentId))
            .doOnNext(t -> require(!t.pending(),"duplicate"))
            .filter(t -> "leave".equals(t.flow().kind())).map(t -> Attendance.leave(t.values()))
            .collectList().doOnNext(leaves -> {
                var now = java.time.LocalDateTime.now(ZONE);
                var before = Attendance.calculate(duty,leaves,now);
                var after = Attendance.calculate(corrected,leaves,now);
                boolean in = "in".equals(side(values));
                require(PunchBook.ISSUES.contains(in ? before.inStatus() : before.outStatus())
                    && "normal".equals(in ? after.inStatus() : after.outStatus()),"time");
            }).then();
    }

    @Transactional
    public Mono<Ticket> decide(String company, Action input) {
        return access.context(company).flatMap(c -> store.lock(c.scope()).then(find(c,input.id()))
            .flatMap(t -> decide(c,t,input)));
    }
    private Mono<Ticket> decide(Context c, Ticket current, Action input) {
        var user = c.actor().user();
        boolean revoke = "revoked".equals(input.decision());
        c.actor().check(c.actor().can(revoke ? "apply" : "review"));
        var next = Workflows.advance(current,input,user);
        var verify = revoke ? Mono.<Void>empty() : directory.mine(c,current.project()).then();
        return verify.then(Mono.defer(() -> "approved".equals(next.status()) ? effect(c,next) : Mono.empty()))
            .then(store.put(c.scope(),"ticket",next.id(),next))
            .flatMap(saved -> saved.pending() ? Mono.just(saved) :
                events.afterCommit(c,saved.project(),"approval",saved.id()).thenReturn(saved));
    }
    // 仅终审通过后，在审批事务内落业务结果。请假由已通过单据实时计算。
    private Mono<Void> effect(Context c, Ticket t) {
        var v = t.values();
        String kind = t.flow().kind();
        return directory.person(c,t.employee()).flatMap(employee -> {
            require(employee.active(today()) && employee.projects().contains(t.project()),"inactive");
            return switch (kind) {
                case "depart", "confirm" -> c.write(employee.projects()).then(store.put(c.scope(),"staff",
                    t.employee(),employee.effective(kind,v.get("effective")))).then();
                case "correct" -> schedule.duty(c,t.employee(),v.get("day")).flatMap(d -> {
                    c.actor().check(t.project().equals(d.project()));
                    return validateCorrection(c,d,v,t.id()).then(Mono.defer(() ->
                        schedule.record(c,d,new Punch(d.employee(),d.day(),side(v),v.get("at"),t.number()),true)));
                }).then();
                case "shift" -> schedule.approvedShift(c,t).then();
                default -> Mono.empty();
            };
        });
    }
    private State state(Ticket t) { return new State(t.id(),t.reference(),t.status()); }

    @Override @Transactional
    public Mono<State> submit(Bill bill) {
        require(Workflows.BILLS.contains(bill.kind()),"warehouse");
        var ref = text(bill.reference());
        return access.context(bill.company()).flatMap(c -> {
            c.actor().check(c.actor().can("apply") && c.sees(bill.project()));
            return store.lock(c.scope()).thenMany(tickets(c))
                .filter(t -> ref.equals(t.reference()) && t.project().equals(bill.project())
                    && t.flow().kind().equals(bill.kind())).singleOrEmpty()
                .doOnNext(t -> c.actor().check(t.applicant().equals(c.actor().user())))
                .switchIfEmpty(Mono.defer(() -> create(c,new Form(null,bill.kind(),0,bill.project(),
                    bill.values(),"",ref),false,true))).map(this::state);
        });
    }
    @Override public Mono<State> status(String company, String id) {
        return access.context(company).flatMap(c -> find(c,id).filter(t -> c.actor().can("all")
            || t.seenBy(c.actor().user())).switchIfEmpty(Mono.error(denied()))).map(this::state);
    }
    @Override @Transactional
    public Mono<State> revoke(String company, String id) {
        return access.context(company).flatMap(c -> store.lock(c.scope()).then(find(c,id)).flatMap(t -> {
            c.actor().check(c.actor().user().equals(t.applicant()));
            return "revoked".equals(t.status()) ? Mono.just(t) :
                decide(c,t,new Action(id,t.step(),"revoked",""));
        })).map(this::state);
    }
    @Override public Flux<Schedule> schedules(String company, String project, String from, String to) {
        return access.context(company).flatMapMany(c -> {
            c.actor().check(c.actor().can("schedule") && c.sees(project));
            require(!date(to).isAfter(date(from).plusDays(92)),"time");
            return TeamCalendar.duties(store,c.scope(),from,to).filter(d -> d.project().equals(project))
                .concatMap(d -> directory.person(c,d.employee()).filter(e -> e.active(d.day()))
                    .map(e -> new Schedule(project,e.id(),d.day(),Attendance.window(d).start().toString(),
                        Attendance.window(d).end().toString())));
        });
    }
}
