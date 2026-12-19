package org.jetlinks.pro.property.oa;

import org.hswebframework.web.exception.BusinessException;
import org.hswebframework.web.id.IDGenerator;

import java.time.*;
import java.util.*;

public final class Office {
    private Office() {}
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static String id() { return IDGenerator.MD5.generate(); }
    public static String today() { return LocalDate.now(ZONE).toString(); }
    public static boolean present(String value) { return value != null && !value.isBlank(); }
    public static BusinessException error(String key) {
        return new BusinessException.NoStackTrace("error.property_oa_" + key, 400);
    }
    public static void require(boolean condition, String key) {
        if (!condition) throw error(key);
    }
    public static String text(String value) {
        require(present(value) && value.length() <= 128, "required");
        return value.trim();
    }
    public static LocalDate date(String value) {
        try { return LocalDate.parse(value); }
        catch (RuntimeException ex) { throw error("time"); }
    }
    public static LocalDateTime time(String value) {
        try { return LocalDateTime.parse(value).withSecond(0).withNano(0); }
        catch (RuntimeException ex) { throw error("time"); }
    }

    public record Company(String id, String name, List<String> projects) {}
    public record Staff(String id, String code, String name, String phone, String department,
                        String job, String joined, String userId, List<String> projects,
                        String confirmed, String departed) {
        public boolean active(String day) {
            return joined.compareTo(day) <= 0 && (!present(departed) || departed.compareTo(day) > 0);
        }
        public boolean deleted() { return present(departed) && departed.compareTo(today()) <= 0; }
        Staff effective(String kind, String day) {
            require(date(day).compareTo(date(joined)) >= 0 && !present(departed), "inactive");
            if ("confirm".equals(kind)) require(!present(confirmed), "inactive");
            return new Staff(id, code, name, phone, department, job, joined, userId, projects,
                "confirm".equals(kind) ? day : confirmed, "depart".equals(kind) ? day : departed);
        }
    }
    // late/early 沿用原班次或考勤组的宽限分钟数，旷工阈值单独保存。旧快照缺省为不计旷工。
    public record Shift(String id, String name, String start, String end, int late, int early,
                        String org, String lunch, String resume, Integer absentLate, Integer absentEarly, String cut) {
        public Shift {
            absentLate = Objects.requireNonNullElse(absentLate,0);
            absentEarly = Objects.requireNonNullElse(absentEarly,0);
            if (!present(cut)) cut = "05:00";
        }
        public Shift(String id, String name, String start, String end, int late, int early) {
            this(id,name,start,end,late,early,null,null,null,0,0,"05:00");
        }
        Shift withGrace(int late, int early) {
            return new Shift(id,name,start,end,late,early,org,lunch,resume,absentLate,absentEarly,cut);
        }
        void checkDepartment(Staff employee) {
            require(!present(org) || org.equals(employee.department()),"shift_department");
        }
    }
    public record Team(String id, String name, String project, List<String> members, String shift,
                       TeamPolicy policy, Long updated, boolean fallback) {
        public Team(String id, String name, String project, List<String> members, String shift) {
            this(id, name, project, members, shift, null, null, false);
        }
        Team withMembers(List<String> ids, long now) {
            return new Team(id, name, project, ids, shift, policy, now, fallback);
        }
    }
    public record Plan(String employee, String project, String day, String shift, String reason) {}
    public record Revision(Plan plan, Shift before, Shift after) {}
    public record Punch(String employee, String day, String side, String at, String note) {}
    public record Duty(String employee, String project, String day, Shift shift,
                       String inAt, String outAt, String correctedIn, String correctedOut) {
        public String key() { return employee + "/" + day; }
        public String actualIn() { return present(correctedIn) ? correctedIn : inAt; }
        public String actualOut() { return present(correctedOut) ? correctedOut : outAt; }
    }
    public record Field(String key, String name, String type, String options) {}
    public record Node(String kind, String target, String field, String limit, String other) {}
    public record Flow(String id, String name, String category, String kind, List<String> projects,
                       List<Field> fields, List<Node> nodes, int version, long published) {}
    public record Form(String id, String flow, int version, String project, Map<String,String> values,
                       String note, String reference) {}
    public record Action(String id, int step, String decision, String note) {}
    public record Step(String kind, String userId, String name) {}
    public record Log(String userId, String action, String note, long at) {}
    public record Ticket(String id, String number, String project, String employee, String applicant,
                         String name, Flow flow, Map<String,String> values, String note, String reference,
                         List<Step> route, int step, String status, List<Log> history, long created) {
        public boolean pending() { return "pending".equals(status); }
        public boolean assigned(String user) { return pending() && user.equals(route.get(step).userId); }
        public boolean seenBy(String user) {
            return applicant.equals(user) || history.stream().anyMatch(h -> user.equals(h.userId)) || assigned(user);
        }
    }
    public record AdjustmentRequest(Plan plan, Shift before) {}
    public record AdjustmentInfo(String name, String code, String department, String job,
                                 String operator, String approval, String reason) {}
    public record Adjustment(String id, String day, String before, String after, long at, AdjustmentInfo info) {}
    public record Change(String id, String project, String employee, String day, String action,
                         String before, String after, String note, String user, long at, AdjustmentInfo adjustment) {}
}
