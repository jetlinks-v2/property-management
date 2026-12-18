package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;
import static org.junit.jupiter.api.Assertions.*;

import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.house.PropertyHouseholdInfo;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

class PropertyMessageTest {
    @Test
    void dataAndRecipientAreNotControlledByCaller() {
        var target =
                MessageAudience.target(
                        new PropertyHouseholdInfo(
                                "p",
                                "s",
                                "12栋/201",
                                "",
                                "c",
                                "u",
                                "周女士",
                                "13800000001",
                                "r",
                                "owner"),
                        null,
                        List.of(
                                new PropertyArrearsSource.Bill(
                                        "c",
                                        "s",
                                        "r",
                                        "2026-10",
                                        "2026-10-31",
                                        new BigDecimal("10.50"),
                                        "物业费"),
                                new PropertyArrearsSource.Bill(
                                        "c",
                                        "s",
                                        "r",
                                        "2026-11",
                                        "2026-11-30",
                                        new BigDecimal("20.10"),
                                        "物业费")),
                        LocalDate.parse("2026-12-01"));
        var a = new MessageAccess.Actor("t", "app", "p", "u", "name", "小区");
        var values = target.values(a, Map.of("管家姓名", "$王"));
        assertEquals("周女士 30.60 31 $王", render("{{业主姓名}} {{欠费金额}} {{逾期天数}} {{管家姓名}}", values));
        assertEquals("138****0001", target.display().phone());
        assertEquals("13800000001", MessageAudience.phone(List.of(target), "r"));
        assertThrows(BusinessException.class, () -> MessageAudience.phone(List.of(target), "other"));
        assertThrows(BusinessException.class, () -> MessageAudience.phone(List.of(), "r"));
        var invalid = new MessageAudience.Target(target.display(), "u", "13800000001#123", null);
        assertThrows(BusinessException.class, () -> MessageAudience.phone(List.of(invalid), "r"));
        assertThrows(BusinessException.class, () -> target.values(a, Map.of("欠费金额", "100")));
        assertThrows(BusinessException.class, () -> render("{{活动名称}}", values));
    }

    @Test
    void projectAndTenantIsolateBusinessId() {
        var a = new MessageAccess.Actor("t", "app", "p", "u", "A", "P");
        var b = new MessageAccess.Actor("t", "app", "q", "u", "A", "Q");
        assertNotEquals(MessageStore.key(a, "batch", "1"), MessageStore.key(b, "batch", "1"));
        assertEquals(MessageStore.key(a, "batch", "1"), MessageStore.key(a, "batch", "1"));
    }

    @Test
    void onlyRealCalendarDaysFire() {
        var p = new Plan("月末", "t", List.of("app"), "monthly", 0, 31, "09:00", Map.of());
        assertEquals(
                ZonedDateTime.of(2027, 3, 31, 9, 0, 0, 0, ZONE).toInstant().toEpochMilli(),
                next(
                        p,
                        ZonedDateTime.of(2027, 1, 31, 9, 0, 0, 0, ZONE)
                                .toInstant()
                                .toEpochMilli()));
        assertThrows(
                BusinessException.class,
                () -> next(new Plan("x", "t", List.of("app"), "yearly", 2, 30, "09:00", null), 0));
    }

    @Test
    void invalidMenusAndUnapprovedTemplatesRejected() {
        assertThrows(
                BusinessException.class,
                () ->
                        account(
                                new Account(
                                        "测试",
                                        "service",
                                        "公司",
                                        "wx0123456789abcdef",
                                        null,
                                        null,
                                        List.of(
                                                new Menu(
                                                        "业主端",
                                                        "view",
                                                        "javascript:alert(1)",
                                                        null,
                                                        null,
                                                        null)))));
        assertThrows(
                BusinessException.class,
                () ->
                        template(
                                new Template(
                                        "测试",
                                        "debt",
                                        "{{欠费金额}}",
                                        List.of("sms"),
                                        null,
                                        null,
                                        null)));
        assertThrows(BusinessException.class, () -> channels(List.of("sms", "sms")));
        assertEquals(1, segments("字".repeat(70)));
        assertEquals(3, segments("字".repeat(135)));
    }
}
