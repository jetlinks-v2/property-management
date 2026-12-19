package org.jetlinks.pro.patrol.service;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.hswebframework.web.exception.BusinessException;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PatrolRosterWorkbookTest {
    @Test void emptyProjectTemplateShowsExampleWithoutImportingIt() throws Exception {
        var month = YearMonth.of(2026, 2);
        var bytes = PatrolRosterWorkbook.template(month, List.of());
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            var sheet = book.getSheet("排班表");
            assertEquals("姓名", sheet.getRow(1).getCell(0).getStringCellValue());
            assertEquals(1, sheet.getRow(2).getCell(1).getNumericCellValue());
            assertEquals(29, sheet.getRow(1).getLastCellNum());
            var example = sheet.getRow(4);
            assertEquals("张三（示例，不导入）", example.getCell(0).getStringCellValue());
            assertEquals("早班", example.getCell(1).getStringCellValue());
            assertEquals("晚班", example.getCell(2).getStringCellValue());
            assertEquals("休息", example.getCell(3).getStringCellValue());
            assertNull(example.getCell(4));
            var shifts = book.getSheet("班次");
            var shiftExamples = shifts.getRow(0).getCell(3).getStringCellValue();
            assertTrue(shiftExamples.contains("早班 08:00–16:00"));
            assertTrue(shiftExamples.contains("晚班 22:00–次日06:00"));
            assertNull(shifts.getRow(1));
        }
        assertTrue(PatrolRosterWorkbook.read(bytes, month).isEmpty());
    }

    @Test void downloadUsesProjectNameAndMonthInFilename() {
        var service = org.mockito.Mockito.mock(PatrolRosterImportService.class);
        var month = YearMonth.of(2026, 12);
        org.mockito.Mockito.when(service.template(month)).thenReturn(reactor.core.publisher.Mono.just(new byte[0]));
        var project = new org.jetlinks.pro.property.base.organization.PropertyProjectInfo("project", "元时代", "org");
        var context = new org.jetlinks.pro.patrol.integration.PatrolProjectContext(List.of(project), project.id(), "app");
        var response = new org.jetlinks.pro.patrol.web.PatrolRosterImportController(service).template(month.toString())
                .contextWrite(reactor.util.context.Context.of(context.getClass(), context)).block();
        assertEquals("元时代_2026-12_排班导入模板.xlsx", response.getHeaders().getContentDisposition().getFilename());
    }

    static byte[] workbook(String user, String shift) throws Exception {
        byte[] template = PatrolRosterWorkbook.template(YearMonth.of(2026, 11), List.of(user));
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(template)); var output = new ByteArrayOutputStream()) {
            var row = book.getSheet("班次").createRow(1);
            row.createCell(0).setCellValue("夜班"); row.createCell(1).setCellValue("22:00"); row.createCell(2).setCellValue("06:00");
            book.getSheet("排班表").getRow(5).createCell(1).setCellValue(shift);
            book.write(output); return output.toByteArray();
        }
    }

    @Test void roundTripRetainsNameAndCrossDayOwnershipAndIgnoresExample() throws Exception {
        var rows = PatrolRosterWorkbook.read(workbook("alice", "夜班"), YearMonth.of(2026, 11));
        assertEquals(1, rows.size()); var row = rows.get(0);
        assertEquals("alice", row.getUserName()); assertNull(row.getUserId()); assertEquals("", row.getRoleId());
        assertEquals(LocalDate.of(2026, 11, 1), row.getBusinessDate());
        assertEquals(8 * 3600000L, row.getEndTime() - row.getStartTime());
        assertEquals(LocalDate.of(2026, 11, 2), Instant.ofEpochMilli(row.getEndTime()).atZone(ZoneId.of("Asia/Shanghai")).toLocalDate());
    }
    @Test void restIsDisplayOnlyAndUnknownShiftsWrongMonthAndDuplicatesFail() throws Exception {
        var rows = PatrolRosterWorkbook.read(workbook("alice", "休息"), YearMonth.of(2026, 11));
        assertTrue(rows.get(0).isRest());
        assertThrows(BusinessException.class, () -> PatrolRosterWorkbook.read(workbook("alice", "不存在"), YearMonth.of(2026, 11)));
        assertThrows(BusinessException.class, () -> PatrolRosterWorkbook.read(workbook("alice", "夜班"), YearMonth.of(2026, 12)));
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(workbook("alice", "夜班"))); var out = new ByteArrayOutputStream()) {
            var row = book.getSheet("排班表").createRow(6);
            row.createCell(0).setCellValue(" alice "); row.createCell(1).setCellValue("夜班");
            book.write(out);
            assertThrows(BusinessException.class, () -> PatrolRosterWorkbook.read(out.toByteArray(), YearMonth.of(2026, 11)));
        }
    }

    @Test void legacyIdBasedHeaderIsRejected() throws Exception {
        var month = YearMonth.of(2026, 11);
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(workbook("张三", "休息")));
             var out = new ByteArrayOutputStream()) {
            book.getSheet("排班表").getRow(1).getCell(0).setCellValue("巡更角色ID（可空）");
            book.write(out);
            assertThrows(BusinessException.class, () -> PatrolRosterWorkbook.read(out.toByteArray(), month));
        }
    }
}
