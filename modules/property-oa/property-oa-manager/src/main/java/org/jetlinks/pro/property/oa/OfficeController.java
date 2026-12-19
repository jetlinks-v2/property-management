package org.jetlinks.pro.property.oa;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.*;
import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.OfficeAccess.*;

@RestController
@RequestMapping("/property/oa")
@Resource(id="property-oa", name="协同办公")
@Authorize
@RequiredArgsConstructor
public class OfficeController {
    private final OfficeDirectory directory;
    private final OfficeSchedule schedule;
    private final OfficeApprovals approvals;
    private final OfficeAccess access;
    private final OfficeStore store;
    private final OfficeSelfService selfService;

    @GetMapping("/{company}/self") @ResourceAction(id="query",name="办公工作台")
    public Mono<OfficeSelfService.View> self(@PathVariable String company, @RequestParam String project,
                                              @RequestParam String from, @RequestParam String to,
                                              @RequestParam(defaultValue="false") boolean calendarOnly) {
        return selfService.read(company, project, from, to, calendarOnly);
    }

    @PostMapping("/{company}/self/punch") @ResourceAction(id="query",name="办公工作台")
    public Mono<Duty> personalPunch(@PathVariable String company, @RequestBody OfficeSelfService.Input input) {
        return selfService.punch(company, input);
    }

    @GetMapping @ResourceAction(id="query",name="办公工作台")
    public Mono<OfficeDirectory.Directory> directory() { return directory.directory(); }

    @GetMapping("/accounts") @ResourceAction(id="staff",name="花名册管理")
    public Mono<List<Login>> accounts(@RequestParam String project, @RequestParam(required=false) String keyword) {
        return access.actor().flatMap(a -> {
            a.check(a.sees(project));
            return access.accounts(project,keyword,null).collectList();
        });
    }

    @PostMapping("/companies") @ResourceAction(id="staff",name="花名册管理")
    public Mono<Company> company(@RequestBody Company company) { return directory.company(company); }

    @PostMapping("/{company}/staff") @ResourceAction(id="staff",name="花名册管理")
    public Mono<List<Staff>> staff(@PathVariable String company,@RequestBody List<Staff> data) {
        return directory.saveStaff(company,data);
    }

    @PostMapping("/{company}/flows") @ResourceAction(id="flow",name="流程管理")
    public Mono<Flow> flow(@PathVariable String company,@RequestBody Flow data) {
        return directory.publish(company,data);
    }

    @PostMapping("/{company}/shifts") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<Shift> shift(@PathVariable String company,@RequestBody Shift data) { return schedule.shift(company,data); }

    @PostMapping("/{company}/shifts/import") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<List<Shift>> importShifts(@PathVariable String company,@RequestBody List<Shift> data) {
        return schedule.importShifts(company,data);
    }

    @PostMapping("/{company}/groups") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<Team> team(@PathVariable String company,@RequestBody Team data) { return schedule.team(company,data); }

    @GetMapping("/{company}/adjustments") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<List<Adjustment>> adjustments(@PathVariable String company,@RequestParam String project) {
        return schedule.adjustments(company,project);
    }

    @PostMapping("/{company}/adjustments") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<Duty> adjust(@PathVariable String company,@RequestBody AdjustmentRequest data) {
        return schedule.adjust(company,data);
    }

    @GetMapping("/{company}/roster") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<List<Duty>> roster(@PathVariable String company,@RequestParam String project,@RequestParam String from) {
        return schedule.week(company,project,from);
    }

    @PostMapping("/{company}/roster-preview") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<List<Revision>> preview(@PathVariable String company,@RequestBody List<Plan> data) {
        return schedule.preview(company,data);
    }

    @PostMapping("/{company}/roster-save") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<Integer> confirm(@PathVariable String company,@RequestBody List<Revision> data) {
        return schedule.confirm(company,data);
    }

    @PostMapping("/{company}/plans") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<List<Duty>> plan(@PathVariable String company,@RequestBody List<Plan> data) { return schedule.plan(company,data); }

    @GetMapping("/{company}/punches") @ResourceAction(id="query",name="办公工作台")
    public Mono<List<PunchBook.Line>> punches(@PathVariable String company,@RequestParam String project,
                                              @RequestParam String from,@RequestParam String to) {
        return access.context(company).flatMap(c -> PunchBook.list(store,c,project,from,to,PunchBook::recorded));
    }

    @GetMapping("/{company}/exceptions") @ResourceAction(id="query",name="办公工作台")
    public Mono<List<PunchBook.Line>> exceptions(@PathVariable String company,@RequestParam String project,
                                                 @RequestParam String from,@RequestParam String to) {
        return access.context(company).flatMap(c -> PunchBook.list(store,c,project,from,to,PunchBook::exception));
    }

    @PostMapping("/{company}/punches") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<Duty> register(@PathVariable String company,@RequestBody PunchBook.Entry data) {
        return schedule.register(company,data);
    }

    @PostMapping("/{company}/punches/{employee}/correct") @ResourceAction(id="apply",name="申请")
    public Mono<Ticket> correct(@PathVariable String company,@PathVariable String employee,@RequestBody Form form) {
        return approvals.correct(company,employee,form);
    }

    @PostMapping("/{company}/punch") @ResourceAction(id="schedule",name="考勤管理")
    public Mono<Duty> punch(@PathVariable String company,@RequestBody Punch data) { return schedule.punch(company,data); }

    @PostMapping("/{company}/apply") @ResourceAction(id="apply",name="申请")
    public Mono<Ticket> apply(@PathVariable String company,@RequestBody Form data,
                              @RequestParam(defaultValue="false") boolean draft) {
        return approvals.apply(company,data,draft);
    }

    @PostMapping("/{company}/review") @ResourceAction(id="review",name="审批")
    public Mono<Ticket> review(@PathVariable String company,@RequestBody Action data) {
        require(!"revoked".equals(data.decision()),"actor");
        return approvals.decide(company,data);
    }

    @PostMapping("/{company}/revoke") @ResourceAction(id="apply",name="申请")
    public Mono<Ticket> revoke(@PathVariable String company,@RequestBody Action data) {
        require("revoked".equals(data.decision()),"actor");
        return approvals.decide(company,data);
    }

    @GetMapping("/{company}/all") @ResourceAction(id="all",name="全部审批")
    public Mono<List<Ticket>> all(@PathVariable String company,@RequestParam String project) {
        return access.context(company).flatMap(c -> {
            c.actor().check(c.sees(project));
            return approvals.tickets(c).filter(t -> project.equals(t.project()) && !"draft".equals(t.status())).collectList();
        });
    }

    public record Summary(String type, String status, long created, String category, String employee,
                          String name, Long finishedAt, Ticket detail) {
        static Summary from(Ticket ticket, boolean includeDetail) {
            Long finishedAt = null;
            if ("approved".equals(ticket.status()) || "rejected".equals(ticket.status())) {
                // 多级审批以最终决定为准，末尾可能还有自动抄送。
                var history = ticket.history();
                for (int i = history.size() - 1; i >= 0; i--) {
                    var log = history.get(i);
                    if (ticket.status().equals(log.action())) {
                        finishedAt = log.at();
                        break;
                    }
                }
            }
            return new Summary(ticket.flow().name(),ticket.status(),ticket.created(),ticket.flow().category(),
                ticket.employee(),ticket.name(),finishedAt,includeDetail ? ticket : null);
        }
    }
    @GetMapping("/reports/workforce") @ResourceAction(id="reports",name="统计报表")
    public Mono<WorkforceReport> workforce() {
        return access.actor().flatMap(actor -> WorkforceReport.read(store, actor, LocalDateTime.now(ZONE)));
    }

    @GetMapping("/{company}/reports") @ResourceAction(id="reports",name="统计报表")
    public Mono<List<Summary>> reports(@PathVariable String company,@RequestParam String project) {
        return access.context(company).flatMap(c -> {
            c.actor().check(c.sees(project));
            // 统计权限不能用于读取完整表单或审批意见。
            boolean includeDetail = c.actor().can("all");
            return approvals.tickets(c).filter(t -> project.equals(t.project()) && !"draft".equals(t.status()))
                .map(t -> Summary.from(t,includeDetail)).collectList();
        });
    }
    public record View(List<Staff> staff,List<Shift> shifts,List<Team> groups,List<Flow> flows,
                       List<Ticket> tickets,List<Attendance.Result> records,List<Change> changes,List<Flow> versions) {}
    @GetMapping("/{company}") @ResourceAction(id="query",name="办公工作台")
    public Mono<View> view(@PathVariable String company,@RequestParam String project,
                           @RequestParam String from,@RequestParam String to) {
        return access.context(company).flatMap(c -> {
            var a = c.actor();
            a.check(c.sees(project));
            boolean hr = a.can("staff") && c.entire();
            var staff = directory.staff(c).filter(e -> hr || e.projects().contains(project)
                && (a.can("schedule") || a.can("reports") || a.can("flow") || a.user().equals(e.userId())))
                .map(e -> hr ? e : new Staff(e.id(),e.code(),e.name(),null,e.department(),e.job(),e.joined(),
                    a.user().equals(e.userId()) ? a.user() : null,List.of(project),e.confirmed(),e.departed()));
            return Mono.zip(staff.collectList(),store.list(c.scope(),"shift",Shift.class).collectList(),
                store.list(c.scope(),"team",Team.class).filter(t -> a.can("schedule") && project.equals(t.project())).collectList(),
                directory.latest(c).map(list -> list.stream().filter(f -> a.can("flow") && c.entire()
                    || f.projects().isEmpty() || f.projects().contains(project)).toList()),
                approvals.tickets(c).filter(t -> project.equals(t.project()) && t.seenBy(a.user())).collectList(),
                schedule.records(c,project,from,to).collectList(),
                store.list(c.scope(),"change",Change.class).filter(v -> a.can("schedule") && project.equals(v.project())
                    && v.day().compareTo(from) >= 0 && v.day().compareTo(to) <= 0).collectList(),
                a.can("flow") && c.entire() ? directory.versions(c).collectList() : Mono.just(List.<Flow>of()))
                .map(v -> new View(v.getT1(),v.getT2(),v.getT3(),v.getT4(),v.getT5(),v.getT6(),v.getT7(),v.getT8()));
        });
    }
}
