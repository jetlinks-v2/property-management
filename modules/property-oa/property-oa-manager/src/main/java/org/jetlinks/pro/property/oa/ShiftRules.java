package org.jetlinks.pro.property.oa;

import java.time.LocalTime;
import java.util.*;
import java.util.regex.Pattern;
import static org.jetlinks.pro.property.oa.Office.*;

final class ShiftRules {
    private ShiftRules() {}
    private static final Pattern CLOCK = Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");
    private static final Set<String> RESERVED = Set.of("休息","请假","未排班","__proto__","prototype","constructor");

    static Shift normalize(Shift input, Shift old) {
        require(input != null,"required");
        String name = text(input.name());
        require(!RESERVED.contains(name) && (old == null ? name.length() <= 12 : old.name().equals(name)), "shift_name");
        var key = present(input.id()) ? text(input.id()) : id();
        require(!"flex".equals(key) && !TeamCalendar.REST.id().equals(key),"required");
        String cut = present(input.cut()) ? input.cut() : "05:00";
        int start = minutes(input.start());
        int duration = offset(start,input.end());
        minutes(cut);
        require(duration > 0 && input.late() >= 0 && input.late() <= 120 && input.early() >= 0 && input.early() <= 120
            && input.absentLate() >= 0 && input.absentLate() <= 1440
            && input.absentEarly() >= 0 && input.absentEarly() <= 1440, "time");
        boolean rest = present(input.lunch()) || present(input.resume());
        if (rest) {
            int from = offset(start,input.lunch());
            int to = offset(start,input.resume());
            require(from > 0 && from < to && to < duration,"time");
        }
        String org = present(input.org()) ? text(input.org()) : null;
        return new Shift(key,name,input.start(),input.end(),input.late(),input.early(),org,
            rest ? input.lunch() : null,rest ? input.resume() : null,input.absentLate(),input.absentEarly(),cut);
    }

    private static int minutes(String value) {
        require(value != null && CLOCK.matcher(value).matches(),"time");
        return LocalTime.parse(value).toSecondOfDay()/60;
    }
    private static int offset(int start, String value) {
        return (minutes(value)-start+1440)%1440;
    }

    // 按名称比对预览后可能并发新增的班次；所有行校验完成后才允许写入。
    static List<Shift> additions(List<Shift> rows, Collection<Shift> existing) {
        var names = new HashMap<String,Shift>();
        for (var s : existing) names.put(s.name(),s);
        var add = new ArrayList<Shift>();
        for (var row : rows) {
            require(row != null && !present(row.id()),"required");
            var shift = normalize(new Shift(null,row.name(),row.start(),row.end(),5,5),null);
            var previous = names.putIfAbsent(shift.name(),shift);
            if (previous == null) add.add(shift);
            else require(shift.start().equals(previous.start()) && shift.end().equals(previous.end()),"duplicate");
        }
        require(!add.isEmpty(),"duplicate");
        return add;
    }
}
