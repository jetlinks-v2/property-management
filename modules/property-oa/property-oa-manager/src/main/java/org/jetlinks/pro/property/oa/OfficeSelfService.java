package org.jetlinks.pro.property.oa;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.OfficeAccess.Context;

/** 员工本人入口。即使账号拥有考勤、报表管理权限，也不扩大个人日历和申请单范围。 */
@Service
@RequiredArgsConstructor
public class OfficeSelfService {
    private final OfficeAccess access;
    private final OfficeDirectory directory;
    private final OfficeStore store;
    private final OfficeSchedule schedule;
    private final OfficeApprovals approvals;

    public record Input(String project, String day, String side, Double latitude, Double longitude,
                        Double accuracy, String bssid) {}
    public record WifiName(String name) {}
    public record Rules(String mode, String cut, Integer late, Integer early, Integer ahead, Integer later,
                        List<TeamPolicy.Place> places, List<WifiName> wifi) {}
    public record Group(String id, String name, String project, Rules policy) {
        static Group of(Team team) {
            var p = team.policy();
            var rules = p == null ? null : new Rules(p.mode(), p.cut(), p.late(), p.early(), p.ahead(), p.later(),
                p.places(), p.wifi().stream().map(w -> new WifiName(w.name())).toList());
            return new Group(team.id(), team.name(), team.project(), rules);
        }
    }
    public record View(Staff me, Group team, String serverTime, List<Attendance.Result> records,
                       List<Flow> flows, List<Shift> shifts, List<Ticket> tickets, List<Change> changes) {}
    private record Calendar(Staff me, Group team, List<Attendance.Result> records, List<Change> changes) {}

    public Mono<View> read(String company, String project, String from, String to, boolean calendarOnly) {
        return access.context(company).flatMap(c -> {
            c.actor().check(c.sees(project));
            long days = ChronoUnit.DAYS.between(date(from), date(to));
            require(days >= 0 && days < 160, "time");
            var now = LocalDateTime.now(ZONE).withNano(0);
            var mine = directory.boundStaff(c, project);
            var tickets = approvals.tickets(c).filter(t -> project.equals(t.project())
                && (calendarOnly ? approvedLeave(t) : t.seenBy(c.actor().user()))).collectList();
            return Mono.zip(mine.map(Optional::of).defaultIfEmpty(Optional.empty()), tickets).flatMap(data -> {
                var personal = data.getT1().map(e -> calendar(c, e, project, from, to, data.getT2(), now))
                    .orElseGet(() -> Mono.just(new Calendar(null, null, List.of(), List.of())));
                if (calendarOnly) return personal.map(a -> new View(a.me, a.team, now.toString(), a.records,
                    List.of(), List.of(), List.of(), a.changes));
                var flows = directory.latest(c).map(list -> list.stream()
                    .filter(f -> f.projects().isEmpty() || f.projects().contains(project)).toList());
                var shifts = store.list(c.scope(), "shift", Shift.class).collectList();
                return Mono.zip(personal, flows, shifts).map(entries -> {
                    var a = entries.getT1();
                    return new View(a.me, a.team, now.toString(), a.records, entries.getT2(), entries.getT3(),
                        data.getT2(), a.changes);
                });
            });
        });
    }

    private Mono<Calendar> calendar(Context c, Staff e, String project, String from, String to,
                                    List<Ticket> tickets, LocalDateTime now) {
        var leaves = tickets.stream().filter(t -> e.id().equals(t.employee()) && approvedLeave(t))
            .map(t -> Attendance.leave(t.values())).toList();
        var records = TeamCalendar.personal(store, c.scope(), from, to, e.id())
            .filter(d -> project.equals(d.project()) && e.active(d.day()))
            .map(d -> Attendance.calculate(d, leaves, now))
            .sort(Comparator.comparing(r -> r.duty().day())).collectList();
        var changes = store.list(c.scope(), "change", Change.class)
            .filter(v -> "adjust".equals(v.action()) && project.equals(v.project()) && e.id().equals(v.employee())
                && v.day().compareTo(from) >= 0 && v.day().compareTo(to) <= 0).collectList();
        var me = new Staff(e.id(), e.code(), e.name(), null, e.department(), e.job(), e.joined(), e.userId(),
            List.of(project), e.confirmed(), e.departed());
        return Mono.zip(records, changes, group(c, e, project))
            .map(data -> new Calendar(me, data.getT3().map(Group::of).orElse(null), data.getT1(), data.getT2()));
    }

    private Mono<Optional<Team>> group(Context c, Staff e, String project) {
        return store.list(c.scope(), "team", Team.class)
            .filter(t -> project.equals(t.project()) && t.members().contains(e.id()))
            .singleOrEmpty().map(Optional::of).defaultIfEmpty(Optional.empty());
    }

    private static boolean approvedLeave(Ticket t) {
        return "approved".equals(t.status()) && "leave".equals(t.flow().kind());
    }

    /** 只接受目标班次日期和打卡方向。身份、时间、已生效请假与考勤组均在公司锁内重新获取。 */
    @Transactional
    public Mono<Duty> punch(String company, Input input) {
        String project = text(input.project());
        String day = date(input.day()).toString();
        return access.context(company).flatMap(c -> c.write(List.of(project)).then(store.lock(c.scope()))
            .then(Mono.defer(() -> directory.mine(c, project)))
            .flatMap(e -> schedule.duty(c, e.id(), day).flatMap(d -> {
                c.actor().check(project.equals(d.project()));
                var leaves = approvals.tickets(c).filter(t -> project.equals(t.project())
                    && e.id().equals(t.employee()) && approvedLeave(t))
                    .map(t -> Attendance.leave(t.values())).collectList();
                return Mono.zip(group(c, e, project), leaves).flatMap(data -> {
                    var now = LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MINUTES);
                    checkWindow(Attendance.calculate(d, data.getT2(), now), input.side(), now);
                    var note = evidence(data.getT1().map(Team::policy).orElse(null), input);
                    return schedule.record(c, d, new Punch(e.id(), day, input.side(), now.toString(), note), false);
                });
            })));
    }

    static void checkWindow(Attendance.Result result, String side, LocalDateTime now) {
        boolean in = "in".equals(side);
        require(in || "out".equals(side), "required");
        var d = result.duty();
        require(!present(in ? d.actualIn() : d.actualOut()), "duplicate");
        require(!"leave".equals(result.inStatus()) && !"leave".equals(result.outStatus()), "punch_leave");
        var start = time(result.start());
        var end = time(result.end());
        boolean flex = "flex".equals(d.shift().id());
        require(in ? !now.isBefore(flex ? start : start.minusHours(8)) && now.isBefore(end)
                   : now.isAfter(start) && (flex ? now.isBefore(end) : !now.isAfter(end.plusHours(8))), "punch_time");
    }

    // 验证设备上报的位置或 BSSID，不接受客户端的“校验成功”标志，不把坐标或网卡地址写入考勤日志。
    static String evidence(TeamPolicy policy, Input input) {
        if (policy == null) return "员工端打卡";
        if (present(input.bssid())) {
            for (var wifi : policy.wifi()) {
                if (wifi.mac().replace('-', ':').equalsIgnoreCase(input.bssid().replace('-', ':')))
                    return "WiFi · " + wifi.name();
            }
        }
        if (TeamPolicy.Place.located(input.latitude(), input.longitude()) && input.accuracy() != null
            && input.accuracy() > 0) {
            for (var place : policy.places()) {
                if (TeamPolicy.Place.located(place.latitude(), place.longitude()) && input.accuracy() <= place.radius()
                    && distance(place, input) <= place.radius()) return "定位 · " + place.name();
            }
        }
        throw error("punch_place");
    }

    private static double distance(TeamPolicy.Place place, Input input) {
        double lat = Math.toRadians(input.latitude() - place.latitude());
        double lon = Math.toRadians(input.longitude() - place.longitude());
        double h = Math.pow(Math.sin(lat / 2), 2) + Math.cos(Math.toRadians(input.latitude()))
            * Math.cos(Math.toRadians(place.latitude())) * Math.pow(Math.sin(lon / 2), 2);
        return 12_742_000d * Math.asin(Math.sqrt(Math.min(1d, h)));
    }
}
