package org.jetlinks.pro.property.oa;

import org.hswebframework.web.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.OfficeSelfService.*;
import static org.junit.jupiter.api.Assertions.*;

class OfficeSelfServiceTest {
    private final String day = "2026-10-12";
    private final Duty night = new Duty("me", "west", day,
        new Shift("night", "夜班", "22:00", "06:00", 0, 0), null, null, null, null);

    private TeamPolicy rules(TeamPolicy.Place place) {
        return new TeamPolicy("roster", List.of(), false, List.of(), List.of(place),
            List.of(new TeamPolicy.Wifi("前台", "01:23:45:67:89:AB")), 0, 0, "05:00", 0, 0);
    }

    @Test void attendanceRulesOnlyRevealNetworkNameAndRequireUsableEvidence() {
        var policy = rules(new TeamPolicy.Place("门岗", 100, 31.2, 121.4));
        policy.validate(Set.of());
        var group = Group.of(new Team("a", "A", "west", List.of("me", "other"), "night", policy, null, false));
        assertEquals(List.of(new WifiName("前台")), group.policy().wifi());
        assertFalse(group.toString().contains("01:23"));
        assertFalse(group.toString().contains("other"));
        assertEquals("定位 · 门岗", evidence(policy, new Input("west", day, "in", 31.2005, 121.4, 5d, null)));
        assertEquals("WiFi · 前台", evidence(policy, new Input("west", day, "in", null, null, null, "01-23-45-67-89-ab")));
        for (var invalid : List.of(
            new Input("west", day, "in", null, null, null, null),
            new Input("west", day, "in", 31.2, 121.402, 5d, "01:23:45:67:89:AC"),
            new Input("west", day, "in", 31.2, 121.4, 110d, null),
            new Input("west", day, "in", 31.2, 121.4, Double.NaN, null))) {
            assertThrows(BusinessException.class, () -> evidence(policy, invalid));
        }
    }

    @Test void legacyPlacesRequireConfigurationBeforeGpsPunch() {
        var legacy = rules(new TeamPolicy.Place("门岗", 100));
        legacy.validate(Set.of());
        var input = new Input("west", day, "in", 31.2, 121.4, 8d, null);
        assertThrows(BusinessException.class, () -> evidence(legacy, input));
        assertThrows(BusinessException.class, () -> rules(new TeamPolicy.Place("门岗", 100, null, 121.4)).validate(Set.of()));
        assertThrows(BusinessException.class, () -> rules(new TeamPolicy.Place("门岗", 100, 91d, 121.4)).validate(Set.of()));
        assertEquals("员工端打卡", evidence(null, input));
    }

    @Test void overnightWindowAndPartialLeaveRespectOriginalStartDate() {
        var at = LocalDateTime.parse(day + "T22:00");
        var result = Attendance.calculate(night, List.of(), at);
        checkWindow(result, "in", at.minusHours(8));
        checkWindow(result, "out", at.plusHours(8));
        assertThrows(BusinessException.class, () -> checkWindow(result, "in", at.minusHours(9)));
        assertThrows(BusinessException.class, () -> checkWindow(result, "in", at.plusHours(8)));
        assertThrows(BusinessException.class, () -> checkWindow(result, "out", at));
        assertThrows(BusinessException.class, () -> checkWindow(result, "out", at.plusHours(17)));
        var full = Attendance.calculate(night, List.of(Attendance.window(night)), at);
        assertThrows(BusinessException.class, () -> checkWindow(full, "in", at));
        var partial = Attendance.calculate(night, List.of(new Attendance.Span(at, at.plusHours(2))), at);
        checkWindow(partial, "in", at.plusHours(2));
        assertThrows(BusinessException.class, () -> checkWindow(partial, "out", at.plusHours(1)));
    }

    @Test void flexibleScheduleCutsOverAtNextOpeningMinute() {
        var flex = new Duty("me", "west", day, new Shift("flex", "自由", "05:00", "05:00", 0, 0),
            null, null, null, null);
        var at = LocalDateTime.parse(day + "T05:00");
        var result = Attendance.calculate(flex, List.of(), at);
        assertThrows(BusinessException.class, () -> checkWindow(result, "in", at.minusMinutes(1)));
        checkWindow(result, "in", at);
        checkWindow(result, "out", at.plusDays(1).minusMinutes(1));
        assertThrows(BusinessException.class, () -> checkWindow(result, "out", at.plusDays(1)));
    }
}
