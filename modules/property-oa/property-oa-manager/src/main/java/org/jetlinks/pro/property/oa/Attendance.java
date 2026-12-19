package org.jetlinks.pro.property.oa;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;

import static org.jetlinks.pro.property.oa.Office.*;

/** 半开区间，夜班计入上班日期。请假仅抵扣排班交集，不抹掉其他时段的缺卡。 */
public final class Attendance {
    private Attendance() {}
    public record Span(LocalDateTime start, LocalDateTime end) {
        public Span { require(start.isBefore(end), "time"); }
        long minutes() { return Duration.between(start, end).toMinutes(); }
        boolean overlaps(Span other) { return start.isBefore(other.end) && end.isAfter(other.start); }
        Span intersection(Span other) {
            return overlaps(other) ? new Span(start.isAfter(other.start) ? start : other.start,
                end.isBefore(other.end) ? end : other.end) : null;
        }
    }
    public record Result(Duty duty, String start, String end, String inStatus, String outStatus,
                         long leaveMinutes, long lateMinutes, long earlyMinutes) {}
    static Span window(Duty d) {
        try {
            var start = date(d.day()).atTime(LocalTime.parse(d.shift().start()));
            var end = date(d.day()).atTime(LocalTime.parse(d.shift().end()));
            if ("flex".equals(d.shift().id()) && start.equals(end)) return new Span(start,start.plusDays(1));
            require(!start.equals(end), "time");
            return new Span(start, end.isBefore(start) ? end.plusDays(1) : end);
        } catch (DateTimeException | NullPointerException ex) { throw error("time"); }
    }
    static Span leave(Map<String,String> values) {
        return new Span(time(values.get("start")), time(values.get("end")));
    }
    private static List<Span> work(Duty d) {
        var span = window(d);
        if (!present(d.shift().lunch())) return List.of(span);
        var lunch = date(d.day()).atTime(LocalTime.parse(d.shift().lunch()));
        var resume = date(d.day()).atTime(LocalTime.parse(d.shift().resume()));
        if (lunch.isBefore(span.start)) lunch = lunch.plusDays(1);
        if (resume.isBefore(span.start)) resume = resume.plusDays(1);
        return List.of(new Span(span.start,lunch),new Span(resume,span.end));
    }
    static String hours(Span leave, List<Duty> duties) {
        long minutes = duties.stream().flatMap(d -> work(d).stream()).map(leave::intersection)
            .filter(Objects::nonNull).mapToLong(Span::minutes).sum();
        require(minutes > 0, "no_duty");
        return BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP)
            .stripTrailingZeros().toPlainString();
    }
    static Result calculate(Duty d, List<Span> leaves, LocalDateTime now) {
        var span = window(d);
        var start = span.start;
        var end = span.end;
        var segments = work(d);
        var parts = leaves.stream().flatMap(l -> segments.stream().map(l::intersection)).filter(Objects::nonNull)
            .sorted(Comparator.comparing(Span::start)).toList();
        long minutes = 0;
        for (var part : parts) {
            minutes += part.minutes();
            if (part.start.equals(start)) start = part.end;
            if (segments.size() == 2 && start.equals(segments.get(0).end)) start = segments.get(1).start;
        }
        for (int i = parts.size() - 1; i >= 0; i--) {
            if (parts.get(i).end.equals(end)) end = parts.get(i).start;
            if (segments.size() == 2 && end.equals(segments.get(1).start)) end = segments.get(0).end;
        }
        long late = present(d.actualIn()) ? Math.max(0, Duration.between(start, time(d.actualIn())).toMinutes()) : 0;
        long early = present(d.actualOut()) ? Math.max(0, Duration.between(time(d.actualOut()), end).toMinutes()) : 0;
        boolean full = minutes >= segments.stream().mapToLong(Span::minutes).sum();
        if ("flex".equals(d.shift().id())) {
            String empty = full ? "leave" : now.isBefore(end) ? "waiting" : "missing";
            return new Result(d,start.toString(),end.toString(),present(d.actualIn()) ? "normal" : empty,
                present(d.actualOut()) ? "normal" : empty,minutes,0,0);
        }
        String in = full ? "leave" : !present(d.actualIn()) ? now.isAfter(start.plusMinutes(d.shift().late()))
            ? "missing" : "waiting" : late > d.shift().late() ? "late" : "normal";
        String out = full ? "leave" : !present(d.actualOut()) ? now.isAfter(end)
            ? "missing" : "waiting" : early > d.shift().early() ? "early" : "normal";
        if (!full && d.shift().absentLate() > 0 && late >= d.shift().absentLate()) in = "absent";
        if (!full && d.shift().absentEarly() > 0 && early >= d.shift().absentEarly()) out = "absent";
        if ("missing".equals(in) && "missing".equals(out)) in = out = "absent";
        return new Result(d, start.toString(), end.toString(), in, out, minutes,
            "late".equals(in) ? late : 0, "early".equals(out) ? early : 0);
    }
    static Duty punch(Duty d, String side, String at, boolean correction) {
        boolean in = "in".equals(side);
        require(in || "out".equals(side), "required");
        var span = window(d);
        var value = time(at);
        require(!value.isBefore(span.start.minusHours(8)) && !value.isAfter(span.end.plusHours(8))
            && !value.isAfter(LocalDateTime.now(ZONE)), "time");
        if ("flex".equals(d.shift().id())) require(!value.isBefore(span.start) && value.isBefore(span.end),"time");
        if (!correction) require(!present(in ? d.actualIn() : d.actualOut()), "duplicate");
        String other = in ? d.actualOut() : d.actualIn();
        if (present(other)) require(in ? value.isBefore(time(other)) : value.isAfter(time(other)), "time");
        return new Duty(d.employee(), d.project(), d.day(), d.shift(),
            in && !correction ? at : d.inAt(), !in && !correction ? at : d.outAt(),
            in && correction ? at : d.correctedIn(), !in && correction ? at : d.correctedOut());
    }
}
