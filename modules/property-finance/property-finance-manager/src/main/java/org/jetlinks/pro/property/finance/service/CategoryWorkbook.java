package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.finance.entity.SubjectCategoryEntity;

import java.io.*;
import java.util.*;

final class CategoryWorkbook {
    private static final String NAME = "目录名称（必填）";
    private static final String PARENT = "上级目录（选填）";
    private static final String SORT = "排序（选填）";
    private static final int LIMIT = 500;

    static byte[] template(List<SubjectCategoryEntity> categories) throws IOException {
        try (var book = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("科目目录");
            sheet.setColumnWidth(0, 28 * 256);
            sheet.setColumnWidth(1, 40 * 256);
            sheet.setColumnWidth(2, 18 * 256);
            sheet.setColumnWidth(3, 3 * 256);
            sheet.setColumnWidth(4, 24 * 256);
            sheet.setColumnWidth(5, 26 * 256);
            sheet.setColumnWidth(6, 13 * 256);
            sheet.setDefaultRowHeightInPoints(24);
            sheet.createFreezePane(0, 1);
            var heading = style(book, IndexedColors.DARK_BLUE, IndexedColors.WHITE, true);
            var example = style(book, IndexedColors.PALE_BLUE, IndexedColors.DARK_BLUE, true);
            var hint = style(book, IndexedColors.LIGHT_CORNFLOWER_BLUE, IndexedColors.DARK_BLUE, false);
            var header = sheet.createRow(0);
            header.setHeightInPoints(30);
            cells(header, 0, heading, NAME, PARENT, SORT);
            var dataText = book.createCellStyle();
            dataText.setDataFormat(book.createDataFormat().getFormat("@"));
            sheet.setDefaultColumnStyle(0, dataText);
            sheet.setDefaultColumnStyle(1, dataText);
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 4, 6));
            cells(header, 4, example, "填写示例（右侧内容不导入）");
            cells(sheet.createRow(1), 4, example, "目录名称", "上级目录", "排序");
            cells(sheet.createRow(2), 4, hint, "物业费", "", "");
            cells(sheet.createRow(3), 4, hint, "能源费", "", "1");
            cells(sheet.createRow(4), 4, hint, "水费", "能源费", "1");
            cells(sheet.createRow(5), 4, hint, "电费", "能源费", "2");
            cells(sheet.createRow(6), 4, hint, "公共照明", "能源费/电费", "1");
            String[] guides = {
                "从 A2 开始填写，每行一个目录。一级目录只填名称。",
                "上级可下拉选择，也可填写本次新增的目录。",
                "多级上级用 / 分隔，缺少的上级会自动创建。",
                "排序从小到大，留空默认为 1。已有目录保留原排序。",
                "每批最多 500 行，含上级在内最多 500 个目录。"
            };
            for (int i = 0; i < guides.length; i++) {
                sheet.addMergedRegion(new CellRangeAddress(i + 8, i + 8, 4, 6));
                cells(sheet.createRow(i + 8), 4, hint, guides[i]);
            }
            var helper = sheet.getDataValidationHelper();
            var order = helper.createValidation(helper.createIntegerConstraint(
                    DataValidationConstraint.OperatorType.BETWEEN, "0", "2147483647"),
                    new CellRangeAddressList(1, LIMIT, 2, 2));
            order.setEmptyCellAllowed(true);
            order.createErrorBox("排序无效", "请填写非负整数或留空");
            order.setShowErrorBox(true);
            sheet.addValidationData(order);
            if (!categories.isEmpty()) {
                var lookup = book.createSheet("项目已有目录");
                var byId = new HashMap<String, SubjectCategoryEntity>();
                for (var category : categories) byId.put(category.getId(), category);
                var paths = new TreeSet<String>();
                for (var category : categories) {
                    var parts = new ArrayDeque<String>();
                    var current = category;
                    while (current != null) {
                        if (parts.size() >= byId.size()) throw error("category_invalid", 400);
                        parts.addFirst(current.getName());
                        current = byId.get(current.getParentId());
                    }
                    paths.add(String.join("/", parts));
                }
                int row = 0;
                for (String path : paths) lookup.createRow(row++).createCell(0).setCellValue(path);
                var range = book.createName();
                range.setNameName("ProjectFolders");
                range.setRefersToFormula("'项目已有目录'!$A$1:$A$" + row);
                var parent = helper.createValidation(helper.createFormulaListConstraint(range.getNameName()),
                        new CellRangeAddressList(1, LIMIT, 1, 1));
                parent.setEmptyCellAllowed(true);
                parent.setShowErrorBox(false);
                sheet.addValidationData(parent);
                book.setSheetHidden(1, true);
            }
            book.write(output);
            return output.toByteArray();
        }
    }

    private static CellStyle style(Workbook book, IndexedColors background, IndexedColors color, boolean bold) {
        var style = book.createCellStyle();
        var font = book.createFont();
        font.setBold(bold);
        font.setColor(color.getIndex());
        style.setFont(font);
        style.setFillForegroundColor(background.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setIndention((short) 1);
        return style;
    }

    private static void cells(Row row, int start, CellStyle style, String... labels) {
        for (int i = 0; i < labels.length; i++) {
            var cell = row.createCell(start + i);
            cell.setCellValue(labels[i]);
            cell.setCellStyle(style);
        }
    }

    static Map<String, Integer> parse(byte[] bytes) {
        try (var book = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            var sheet = book.getSheetAt(0);
            var header = sheet.getRow(0);
            if (!NAME.equals(cell(header, 0)) || !PARENT.equals(cell(header, 1)) || !SORT.equals(cell(header, 2)))
                throw error("category_excel_invalid", 400);
            var paths = new LinkedHashMap<String, Integer>();
            var explicit = new HashSet<String>();
            for (Row row : sheet) {
                if (row.getRowNum() == 0) continue;
                int line = row.getRowNum() + 1;
                var name = cell(row, 0);
                var parent = cell(row, 1);
                var sort = cell(row, 2);
                if (name.isEmpty() && parent.isEmpty() && sort.isEmpty()) continue;
                if (line > LIMIT + 1) throw error("category_excel_invalid", 400);
                if (name.isBlank() || name.length() > 100 || name.contains("/"))
                    throw SubjectExcelService.rowError(line, NAME);
                int order;
                try {
                    order = sort.isEmpty() ? 1 : Integer.parseInt(sort);
                    if (order < 0) throw new NumberFormatException();
                } catch (NumberFormatException e) {
                    throw SubjectExcelService.rowError(line, SORT);
                }
                String prefix = "";
                if (!parent.isEmpty()) {
                    for (String part : parent.split("/", -1)) {
                        var key = part.trim();
                        if (key.isBlank() || key.length() > 100)
                            throw SubjectExcelService.rowError(line, PARENT);
                        paths.putIfAbsent(prefix + key, 1);
                        if (paths.size() > LIMIT) throw error("category_excel_invalid", 400);
                        prefix += key + "/";
                    }
                }
                String path = prefix + name;
                if (!explicit.add(path)) throw SubjectExcelService.rowError(line, NAME);
                paths.put(path, order);
                if (paths.size() > LIMIT) throw error("category_excel_invalid", 400);
            }
            if (paths.isEmpty()) throw SubjectExcelService.rowError(2, NAME);
            return paths;
        } catch (BusinessException failure) {
            throw failure;
        } catch (Exception failure) {
            throw error("category_excel_invalid", 400);
        }
    }

    private static String cell(Row row, int index) {
        var cell = row == null ? null : row.getCell(index);
        if (cell == null) return "";
        if (cell.getCellType() == CellType.FORMULA || cell.getCellType() == CellType.ERROR)
            throw SubjectExcelService.rowError(row.getRowNum() + 1, index == 0 ? NAME : index == 1 ? PARENT : SORT);
        if (cell.getCellType() == CellType.NUMERIC)
            return java.math.BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros().toPlainString();
        return new DataFormatter(Locale.ROOT).formatCellValue(cell).trim();
    }
}
