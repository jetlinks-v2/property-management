package org.jetlinks.pro.patrol.service;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.patrol.entity.PatrolRosterEntity;
import java.io.*;
import java.time.*;
import java.util.*;

/** 月排班交换格式：四行表头、第五行示例、第六行起数据；班次由同一工作簿明确给出。 */
public final class PatrolRosterWorkbook {
    public static final int MAX_ROWS = 1000;
    private static final String NAME_HEADER = "姓名";
    private static final int FIRST_DATA_ROW = 5;
    private static final String EXAMPLE_EARLY_SHIFT = "早班";
    private static final String EXAMPLE_LATE_SHIFT = "晚班";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private PatrolRosterWorkbook() {}

    public static byte[] template(YearMonth month, Collection<String> names) throws IOException {
        try (var book = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("排班表");
            sheet.createRow(0).createCell(0).setCellValue(month.toString());
            var header = sheet.createRow(1);
            header.createCell(0).setCellValue(NAME_HEADER);
            var dates = sheet.createRow(2);
            dates.createCell(0).setCellValue("第6行起填写；班次名称须与「班次」表一致");
            var weeks = sheet.createRow(3);
            weeks.createCell(0).setCellValue("休息直接填「休息」，未排班留空");
            for (int d = 1; d <= month.lengthOfMonth(); d++) {
                header.createCell(d).setCellValue(month.getMonthValue() + "月");
                dates.createCell(d).setCellValue(d);
                weeks.createCell(d).setCellValue("周" + "一二三四五六日".charAt(month.atDay(d).getDayOfWeek().getValue() - 1));
            }
            var example = sheet.createRow(FIRST_DATA_ROW - 1);
            example.createCell(0).setCellValue("张三（示例，不导入）");
            example.createCell(1).setCellValue(EXAMPLE_EARLY_SHIFT);
            example.createCell(2).setCellValue(EXAMPLE_LATE_SHIFT);
            example.createCell(3).setCellValue("休息");
            int index = FIRST_DATA_ROW;
            for (String name : names) {
                if (index >= MAX_ROWS + FIRST_DATA_ROW) throw invalid();
                sheet.createRow(index++).createCell(0).setCellValue(name);
            }
            sheet.setColumnWidth(0, 46 * 256);
            for (int d = 1; d <= month.lengthOfMonth(); d++) sheet.setColumnWidth(d, 12 * 256);
            sheet.createFreezePane(1, FIRST_DATA_ROW);
            var shifts = book.createSheet("班次");
            var titles = shifts.createRow(0);
            titles.createCell(0).setCellValue("班次名称（休息无需配置）");
            titles.createCell(1).setCellValue("开始时间 HH:mm");
            titles.createCell(2).setCellValue("结束时间 HH:mm（小于开始表示跨天）");
            // 班次示例放在表头说明中，不占用可导入的班次行。
            titles.createCell(3).setCellValue("示例（不导入）：" + EXAMPLE_EARLY_SHIFT + " 08:00–16:00；"
                + EXAMPLE_LATE_SHIFT + " 22:00–次日06:00");
            for (int i = 0; i < 3; i++) shifts.setColumnWidth(i, 42 * 256);
            shifts.setColumnWidth(3, 75 * 256);
            book.write(bytes);
            return bytes.toByteArray();
        }
    }

    public static List<PatrolRosterEntity> read(byte[] bytes, YearMonth month) throws IOException {
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            var sheet = book.getSheet("排班表");
            var shiftSheet = book.getSheet("班次");
            if (sheet == null || shiftSheet == null || !month.toString().equals(cell(sheet.getRow(0), 0))
                    || !NAME_HEADER.equals(cell(sheet.getRow(1), 0))
                    || sheet.getLastRowNum() >= MAX_ROWS + FIRST_DATA_ROW || shiftSheet.getLastRowNum() > 100) throw invalid();
            for (int day = 1; day <= month.lengthOfMonth(); day++) {
                if (!Integer.toString(day).equals(cell(sheet.getRow(2), day))) throw invalid();
            }
            Map<String, LocalTime[]> shifts = new HashMap<>();
            for (int i = 1; i <= shiftSheet.getLastRowNum(); i++) {
                var row = shiftSheet.getRow(i);
                String name = cell(row, 0);
                if (name.isEmpty()) continue;
                if (name.length() > 128 || name.equals("休息") || shifts.containsKey(name)) throw invalid();
                try {
                    var start = LocalTime.parse(cell(row, 1));
                    var end = LocalTime.parse(cell(row, 2));
                    if (start.equals(end)) throw invalid();
                    shifts.put(name, new LocalTime[]{start, end});
                } catch (java.time.format.DateTimeParseException error) { throw invalid(); }
            }
            List<PatrolRosterEntity> result = new ArrayList<>();
            Map<String, Set<Integer>> seen = new HashMap<>();
            for (int i = FIRST_DATA_ROW; i <= sheet.getLastRowNum(); i++) {
                var row = sheet.getRow(i);
                String userName = cell(row, 0);
                for (int d = 1; d <= month.lengthOfMonth(); d++) {
                    String shift = cell(row, d);
                    if (shift.isEmpty()) continue;
                    if (userName.isBlank() || !seen.computeIfAbsent(userName, ignore -> new HashSet<>()).add(d)) throw invalid();
                    boolean rest = "休息".equals(shift);
                    var time = shifts.get(shift);
                    if (!rest && time == null) throw invalid();
                    var date = month.atDay(d);
                    var start = date.atTime(rest ? LocalTime.MIDNIGHT : time[0]);
                    var end = rest ? start.plusDays(1) : date.atTime(time[1]);
                    if (!end.isAfter(start)) end = end.plusDays(1);
                    var item = new PatrolRosterEntity();
                    item.setRoleId(""); item.setUserName(userName); item.setBusinessDate(date);
                    item.setName(shift); item.setShiftName(shift); item.setRest(rest);
                    item.setStartTime(start.atZone(ZONE).toInstant().toEpochMilli());
                    item.setEndTime(end.atZone(ZONE).toInstant().toEpochMilli());
                    result.add(item);
                }
                // 不允许把月底外的排班误当有效数据。
                if (row != null) for (int col = month.lengthOfMonth() + 1; col < row.getLastCellNum(); col++)
                    if (!cell(row, col).isEmpty()) throw invalid();
            }
            return result;
        }
    }

    private static String cell(Row row, int column) {
        Cell cell = row == null ? null : row.getCell(column);
        if (cell == null) return "";
        if (cell.getCellType() == CellType.FORMULA) throw invalid();
        return new DataFormatter(Locale.ROOT).formatCellValue(cell).trim();
    }
    static BusinessException invalid() { return new BusinessException("error.patrol.roster.workbook"); }
}
