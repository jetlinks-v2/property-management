package org.jetlinks.pro.property.oa;

import org.hswebframework.web.exception.BusinessException;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.Attendance.*;

class OfficeRulesTest {
    private final Shift shift = new Shift("s","夜班","20:00","06:00",5,5);
    private final Duty day = new Duty("e","p","2025-11-01",shift,null,null,null,null);
    private final Staff e = new Staff("e","01","甲",null,null,"主管","2024-01-01","u",List.of("p","q"),null,null);
    private final LocalDateTime after = time("2025-11-02T07:00");

    @Test void flexibleAttendanceAndCalendarExceptions() {
        var shifts = Map.of("s",shift);
        var required = new TeamPolicy.ExceptionDay("must","2026-01-01","s",null);
        var wifi = new TeamPolicy.Wifi("office","12:34:56:78:ab:cd");
        var policy = new TeamPolicy("flex",Collections.nCopies(7,"s"),true,List.of(required),
            List.of(),List.of(wifi),10,5,"05:00",0,0);
        policy.validate(shifts.keySet());
        assertEquals(10,policy.resolve(date("2026-01-01"),shifts).late());
        assertNull(policy.resolve(date("2026-01-02"),shifts));
        var flex = policy.resolve(date("2026-01-04"),shifts);
        var duty = new Duty("e","p","2026-01-04",flex,"2026-01-04T12:00","2026-01-04T15:00",null,null);
        assertEquals(1440,window(duty).minutes());
        var result = calculate(duty,List.of(),time("2026-01-05T06:00"));
        assertEquals("normal",result.inStatus());
        assertEquals("normal",result.outStatus());
        var invalid = new TeamPolicy("fixed",policy.week(),false,List.of(required,required),List.of(),
            List.of(wifi),5,5,"05:00",0,0);
        assertThrows(BusinessException.class,() -> invalid.validate(shifts.keySet()));
    }

    @Test void nightShiftRestAndAbsenceAreIndependentOfGroupGrace() {
        var night = ShiftRules.normalize(new Shift("s","夜班","20:00","06:00",5,5,
            null,"23:30","00:30",60,30,"05:00"),null).withGrace(10,10);
        var d = new Duty("e","p",day.day(),night,"2025-11-01T21:00","2025-11-02T05:31",null,null);
        var span = window(d);
        assertEquals("9",hours(span,List.of(d)));
        assertEquals("absent",calculate(d,List.of(),after).inStatus());
        assertEquals("early",calculate(d,List.of(),after).outStatus());
        assertEquals(540,calculate(d,List.of(span),after).leaveMinutes());
        assertEquals("leave",calculate(d,List.of(span),after).inStatus());
        assertEquals("2025-11-02T00:30",calculate(d,List.of(new Span(span.start(),time("2025-11-02T00:00"))),after).start());
        assertThrows(BusinessException.class,() -> ShiftRules.normalize(new Shift("s","夜班","20:00","06:00",5,5,
            null,"23:30","18:30",60,30,"05:00"),null));
    }

    @Test void missingAndFullLeave() {
        var missing = calculate(day,List.of(),after);
        assertEquals("absent",missing.inStatus());
        assertEquals("absent",missing.outStatus());
        var full = calculate(day,List.of(window(day)),after);
        assertEquals("leave",full.inStatus());
        assertEquals(600,full.leaveMinutes());
        assertEquals("waiting",calculate(day,List.of(),time("2025-11-01T19:50")).inStatus());
    }
    @Test void partialLeaveAtBothEnds() {
        var d = punch(punch(day,"in","2025-11-01T21:10",false),"out","2025-11-02T04:50",false);
        var result = calculate(d,List.of(new Span(time("2025-11-01T18:00"),time("2025-11-01T21:00")),
            new Span(time("2025-11-02T05:00"),after)),after);
        assertEquals("late",result.inStatus());
        assertEquals("early",result.outStatus());
        assertEquals(120,result.leaveMinutes());
        assertEquals(10,result.lateMinutes());
        assertEquals(10,result.earlyMinutes());
    }
    @Test void overnightAndMultiDay() {
        var next = new Duty("e","p","2025-11-02",shift,null,null,null,null);
        assertEquals("11.5",hours(new Span(time("2025-11-01T21:30"),time("2025-11-02T23:00")),List.of(day,next)));
        assertFalse(window(day).overlaps(new Span(window(day).end(),after)));
        assertThrows(BusinessException.class, () -> hours(new Span(window(day).end(),after),List.of(day)));
    }
    @Test void keepOriginalPunch() {
        var raw = punch(day,"in","2025-11-01T21:00",false);
        assertThrows(BusinessException.class, () -> punch(raw,"in","2025-11-01T20:00",false));
        var corrected = punch(raw,"in","2025-11-01T20:00",true);
        assertEquals(raw.inAt(),corrected.inAt());
        assertEquals("normal",calculate(corrected,List.of(),after).inStatus());
        assertEquals("missing",calculate(corrected,List.of(),after).outStatus());
    }
    @Test void departureRetainsHistory() {
        var former = e.effective("depart","2025-01-01");
        assertTrue(former.active("2024-12-31"));
        assertFalse(former.active("2025-01-01"));
        assertEquals(e.projects(),former.projects());
        assertThrows(BusinessException.class, () -> former.effective("confirm","2025-01-02"));
    }
    private Flow flow() {
        return new Flow(null,"费用","行政","custom",List.of(),List.of(new Field("sum","金额","number","")),
            List.of(new Node("branch","role:主管","sum","8","b"),new Node("cc","b",null,null,null)),0,0);
    }
    private Flow withCategory(Flow source, String category) {
        return new Flow(source.id(), source.name(), category, "custom", source.projects(), source.fields(),
            source.nodes(), source.version(), source.published());
    }
    @Test void customCategoriesValidateAndCanBeReused() {
        for (var category : List.of("", "  ", " 全部 ", "123456789012345")) {
            assertThrows(BusinessException.class, () -> Workflows.publish(withCategory(flow(), category), List.of()));
        }
        assertThrows(BusinessException.class, () -> Workflows.publish(withCategory(flow(), null), List.of()));
        var custom = Workflows.publish(withCategory(flow(), " 考勤 "), Workflows.presets());
        assertEquals("考勤", custom.category());
        var changed = Workflows.publish(withCategory(custom, "12345678901234"), List.of(custom));
        assertEquals("12345678901234", changed.category());
        assertEquals(2, changed.version());
    }
    @Test void presetCategoriesCannotBeChangedBySendingCustomKind() {
        var presets = Workflows.presets();
        for (var preset : presets) {
            assertThrows(BusinessException.class, () -> Workflows.publish(withCategory(preset, "物业"), presets));
            var published = Workflows.publish(preset, presets);
            assertEquals(preset.category(), published.category());
            assertThrows(BusinessException.class, () -> Workflows.publish(withCategory(published, "物业"), List.of(published)));
        }
    }
    @Test void roleScopeAndThreshold() {
        var other = new Staff("b","02","乙",null,null,"经理","2024-01-01","v",List.of("p"),null,null);
        var flow = Workflows.publish(flow(),List.of());
        assertEquals("u",Workflows.route(flow,Map.of("sum","8"),List.of(e,other),"p").get(0).userId());
        assertEquals("v",Workflows.route(flow,Map.of("sum","8.01"),List.of(e,other),"p").get(0).userId());
        assertThrows(BusinessException.class,() -> Workflows.route(flow,Map.of("sum","8"),List.of(e,other),"q"));
        assertThrows(BusinessException.class,() -> Workflows.route(flow,Map.of("sum","8"),List.of(e,e,other),"p"));
        var next = Workflows.publish(flow,List.of(flow));
        assertEquals(2,next.version());
        assertThrows(BusinessException.class, () -> Workflows.publish(flow,List.of(next)));
    }
    @Test void approvalRequiresAssignedActorAndCurrentStep() {
        var t = new Ticket("1","OA-01","p","e","u","甲",flow(),Map.of(),"",null,
            List.of(new Step("approve","v","乙"),new Step("cc","w","丙"),new Step("approve","x","丁")),
            0,"pending",List.of(),0);
        var action = new Action("1",0,"approved","");
        assertFalse(t.seenBy("w"));
        assertThrows(BusinessException.class,() -> Workflows.advance(t,action,"u"));
        var next = Workflows.advance(t,action,"v");
        assertTrue(next.seenBy("w"));
        assertTrue(next.assigned("x"));
        assertThrows(BusinessException.class,() -> Workflows.advance(next,action,"v"));
        var done = Workflows.advance(next,new Action("1",2,"approved",""),"x");
        assertEquals("approved",done.status());
        assertThrows(BusinessException.class,() -> Workflows.advance(done,action,"v"));
        assertSame(t.flow(),done.flow());
    }
}
