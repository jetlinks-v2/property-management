package org.jetlinks.pro.property.base.excel;

import static org.junit.jupiter.api.Assertions.*;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.hswebframework.web.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBufferUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.*;

class ArchiveImportSchemaTest {
    @Test
    void personalAndCompanyTemplatesOnlyContainTheirFormFieldsAndRejectWrongType()
            throws Exception {
        var personal = ArchiveImportSchema.columns("person");
        var company = ArchiveImportSchema.columns("company");
        assertTrue(personal.containsAll(List.of("gender", "parkingArea", "parkingSpace", "resident", "personalPlates")));
        assertTrue(company.containsAll(List.of("industry", "contactMobile", "companyTelephone", "plateNumbers", "taxNumber")));
        assertFalse(personal.contains("creditCode"));
        assertFalse(company.contains("nature"));
        assertTrue(personal.stream().noneMatch(k -> k.endsWith("Id") || k.equals("familyGroup")));
        var data =
                new ArchiveExcel.SheetData(
                        "导入数据",
                        personal,
                        List.of(
                                Map.of(
                                        "spacePath",
                                        "园区/101",
                                        "personName",
                                        "张三",
                                        "telephone",
                                        "00123")));
        var bytes = bytes(new ArchiveExcel.Document("个人.xlsx", data, List.of()));
        assertEquals("00123", ArchiveExcel.read(bytes, personal).get(0).get("telephone"));
        assertThrows(BusinessException.class, () -> ArchiveExcel.read(bytes, company));
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes));
                var oldTemplate = new ByteArrayOutputStream()) {
            workbook.getSheetAt(0).getRow(0).getCell(0).setCellValue("完整空间路径");
            workbook.write(oldTemplate);
            assertEquals("园区/101", ArchiveExcel.read(oldTemplate.toByteArray(), personal).get(0).get("spacePath"));
        }
    }

    @Test
    void dropdownsUseNamedRangesForLongListsAndTemplatesExcludeFamilyAndTime() throws Exception {
        var columns = ArchiveImportSchema.columns("person");
        assertFalse(columns.contains("startTime"));
        assertTrue(columns.stream().noneMatch(c -> c.startsWith("family")));
        var document =
                new ArchiveExcel.Document(
                        "模板.xlsx",
                        new ArchiveExcel.SheetData("导入数据", columns, List.of()),
                        List.of(),
                        Map.of(
                                "spacePath",
                                List.of("园区/1栋/101", "园区/1栋/102"),
                                "nature",
                                java.util.stream.IntStream.range(0, 1001)
                                        .mapToObj(i -> "客户性质" + i)
                                        .toList()));
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes(document)))) {
            assertEquals(
                    "完整房屋路径", workbook.getSheetAt(0).getRow(0).getCell(0).getStringCellValue());
            assertEquals(2, workbook.getSheetAt(0).getDataValidations().size());
            assertTrue(workbook.isSheetVeryHidden(workbook.getSheetIndex("_导入选项")));
            assertTrue(
                    workbook.getAllNames().stream()
                            .anyMatch(n -> n.getRefersToFormula().contains("$1001")));
            var spaceDropdown =
                    workbook.getSheetAt(0).getDataValidations().stream()
                            .filter(
                                    v ->
                                            v.getRegions()
                                                            .getCellRangeAddresses()[0]
                                                            .getFirstColumn()
                                                    == 0)
                            .findFirst()
                            .orElseThrow();
            var source =
                    new org.apache.poi.ss.util.AreaReference(
                                    workbook.getName(
                                                    spaceDropdown
                                                            .getValidationConstraint()
                                                            .getFormula1())
                                            .getRefersToFormula(),
                                    org.apache.poi.ss.SpreadsheetVersion.EXCEL2007)
                            .getFirstCell();
            assertEquals(
                    "园区/1栋/101",
                    workbook.getSheet(source.getSheetName())
                            .getRow(source.getRow())
                            .getCell(source.getCol())
                            .getStringCellValue());
            assertTrue(
                    workbook.getSheetAt(0).getDataValidations().stream()
                            .allMatch(
                                    v ->
                                            v.getRegions().getCellRangeAddresses()[0].getLastRow()
                                                    == 1048575));
            assertTrue(
                    workbook.getSheetAt(0).getDataValidations().stream()
                            .allMatch(v -> v.getShowErrorBox()));
        }
    }

    @Test
    void requiredHeadersAreRedForEachTemplateAndExamplesAreNeverImported() throws Exception {
        var required =
                Map.of(
                        "house", Set.of("完整房屋路径", "房屋类型", "房态", "计费面积（㎡）"),
                        "person", Set.of("完整房屋路径", "客户名称", "入住日期", "联系电话", "客户性质", "初始密码", "确认密码"),
                        "company", Set.of("完整房屋路径", "企业名称", "入驻日期", "企业联系电话", "经办人 / 店长姓名", "经办人手机号", "初始密码", "确认密码"));
        for (var type : required.keySet()) {
            var columns = ArchiveImportSchema.columns(type);
            var document =
                    new ArchiveExcel.Document(
                            "模板.xlsx",
                            new ArchiveExcel.SheetData("导入数据", columns, List.of()),
                            List.of(
                                    new ArchiveExcel.SheetData(
                                            "填写示例",
                                            columns,
                                            List.of(Map.of("spacePath", "园区/101")))));
            var bytes = bytes(document);
            try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                for (var sheet : List.of(book.getSheetAt(0), book.getSheet("填写示例"))) {
                    for (var cell : sheet.getRow(0)) {
                        var font = book.getFontAt(cell.getCellStyle().getFontIndex());
                        assertEquals(
                                required.get(type).contains(cell.getStringCellValue())
                                        ? org.apache.poi.ss.usermodel.IndexedColors.RED.getIndex()
                                        : org.apache.poi.ss.usermodel.IndexedColors.BLACK
                                                .getIndex(),
                                font.getColor());
                    }
                }
            }
            assertEquals(
                    "error.property_excel_limit",
                    assertThrows(BusinessException.class, () -> ArchiveExcel.read(bytes, columns))
                            .getI18nCode());
        }
    }

    @Test
    void localDateTimeIsStrictAndRetainsTimeOfDay() {
        var date =
                ArchiveExcel.date(Map.of("startTime", "2026-11-04 09:30:15"), "startTime", 2, true);
        assertEquals(
                java.time.LocalDateTime.of(2026, 11, 4, 9, 30, 15)
                        .atZone(java.time.ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli(),
                date);
        assertThrows(
                BusinessException.class,
                () ->
                        ArchiveExcel.date(
                                Map.of("startTime", "2026-02-30 09:30:15"), "startTime", 7, true));
    }

    static byte[] bytes(ArchiveExcel.Document document) {
        var buffer = DataBufferUtils.join(ArchiveExcel.write(document)).block();
        try {
            var bytes = new byte[buffer.readableByteCount()];
            buffer.read(bytes);
            return bytes;
        } finally {
            DataBufferUtils.release(buffer);
        }
    }
}
