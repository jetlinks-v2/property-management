package org.jetlinks.pro.patrol.web;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.jetlinks.pro.patrol.service.PatrolAnomalyService.Row;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;

final class PatrolAnomalyExport {
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));

    static byte[] write(List<Row> rows) throws IOException {
        try (var workbook = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("异常统计");
            writeRow(sheet.createRow(0), "所属项目", "归属日期", "巡更点位", "点位分类", "巡更人",
                    "巡更角色", "打卡时间", "异常检查项", "处理状态", "报事单号");
            int index = 1;
            for (var row : rows) {
                writeRow(sheet.createRow(index++), row.projectName(), row.belongDate(), row.pointName(),
                        row.categoryName(), row.userName(), row.roleName(),
                        row.checkedAt() == null ? "" : DATE_TIME.format(Instant.ofEpochMilli(row.checkedAt())),
                        String.join("、", row.items()), row.repairOrderNumber() == null ? "待处理" : "已转报事",
                        row.repairOrderNumber());
            }
            int[] widths = {20, 14, 25, 18, 18, 18, 23, 38, 16, 28};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static void writeRow(org.apache.poi.ss.usermodel.Row row, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            row.createCell(i).setCellValue(Objects.toString(cells[i], ""));
        }
    }
}
