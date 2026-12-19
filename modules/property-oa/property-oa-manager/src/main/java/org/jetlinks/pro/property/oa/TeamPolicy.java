package org.jetlinks.pro.property.oa;

import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;
import static org.jetlinks.pro.property.oa.Office.*;

/** 周一至周日按顺序存班次 ID，空字符串表示休息。旧考勤组没有 policy，沿用个人排班。 */
public record TeamPolicy(String mode, List<String> week, boolean holiday, List<ExceptionDay> dates,
                         List<Place> places, List<Wifi> wifi, Integer late, Integer early,
                         String cut, Integer ahead, Integer later) {
    public record ExceptionDay(String kind, String day, String shift, String note) {}
    /** WGS84 经纬度成对保存。旧配置只有地点名和半径，可查看但不得用于定位校验。 */
    public record Place(String name, Integer radius, Double latitude, Double longitude) {
        public Place(String name, Integer radius) { this(name, radius, null, null); }
        static boolean located(Double latitude, Double longitude) {
            return latitude != null && longitude != null && Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180;
        }
    }
    public record Wifi(String name, String mac) {}
    private static final Pattern MAC = Pattern.compile("(?i)([a-f0-9]{2}[:-]){5}[a-f0-9]{2}");
    // 仅对原型已提供的 2026 年日历生效，其他年份使用手动维护的补充休假。
    static boolean holiday2026(LocalDate day) {
        if (day.getYear() != 2026) return false;
        int d = day.getDayOfMonth();
        return switch (day.getMonthValue()) {
            case 1 -> d <= 3;
            case 2 -> d >= 15 && d <= 23;
            case 4 -> d >= 4 && d <= 6;
            case 5 -> d <= 5;
            case 6 -> d >= 19 && d <= 21;
            case 9 -> d >= 25 && d <= 27;
            case 10 -> d <= 7;
            default -> false;
        };
    }
    private static boolean between(Integer v, int min, int max) {
        return v != null && v >= min && v <= max;
    }
    void validate(Set<String> shifts) {
        require(mode != null && Set.of("fixed","flex","roster").contains(mode), "required");
        require(between(late,0,60) && between(early,0,60) && between(ahead,0,1440)
            && between(later,0,1440) && present(cut) && cut.matches("([01]\\d|2[0-3]):[0-5]\\d"), "time");
        require(places != null && wifi != null && !(places.isEmpty() && wifi.isEmpty()), "required");
        for (var p : places) {
            require(p != null && between(p.radius(),1,5000),"required");
            require(p.latitude() == null && p.longitude() == null || Place.located(p.latitude(),p.longitude()),"field");
            text(p.name());
        }
        for (var w : wifi) {
            require(w != null && present(w.mac()) && MAC.matcher(w.mac()).matches(),"required");
            text(w.name());
        }
        if ("roster".equals(mode)) return;
        require(week != null && week.size() == 7 && week.stream().anyMatch(Office::present)
            && week.stream().allMatch(s -> s != null && (s.isEmpty() || shifts.contains(s))), "missing");
        require(dates != null, "required");
        Set<String> unique = new HashSet<>();
        for (var e : dates) {
            require(e != null && e.kind() != null && Set.of("must","skip","holiday").contains(e.kind()),"required");
            require(unique.add(date(e.day()).toString()),"duplicate");
            if ("must".equals(e.kind())) require(shifts.contains(text(e.shift())), "missing");
            if (present(e.note())) text(e.note());
        }
    }
    Shift resolve(LocalDate day, Map<String,Shift> shifts) {
        if ("roster".equals(mode)) return null;
        var special = dates.stream().filter(e -> e.day().equals(day.toString())).findFirst().orElse(null);
        boolean must = special != null && "must".equals(special.kind());
        if (!must && ((special != null && "skip".equals(special.kind()))
            || holiday && (special != null || holiday2026(day)))) return null;
        var s = shifts.get(must ? special.shift() : week.get(day.getDayOfWeek().getValue()-1));
        if (s == null) return null;
        if (!must && "flex".equals(mode)) return new Shift("flex","自由工时",cut,cut,0,0);
        return s.withGrace(late,early);
    }
}
