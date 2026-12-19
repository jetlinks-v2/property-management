package org.jetlinks.pro.property.base.service;

import static org.jetlinks.pro.property.base.excel.ArchiveExcel.*;

import org.hswebframework.web.exception.BusinessException;

import java.util.*;
import java.util.stream.Collectors;

/** 仅在调用方已按资产权限取得的参考数据中精确匹配；不按重名结果取第一条。 */
final class ArchiveImportMatcher {
    private ArchiveImportMatcher() {}

    static List<Map<String, Object>> resolve(
            List<Map<String, Object>> rows,
            String type,
            List<PropertyHouseService.HouseView> spaces) {
        var spaceIndex =
                spaces.stream()
                        .filter(s -> "house".equals(type) || (s.isRoom() && Boolean.TRUE.equals(s.getCompleted())))
                        .filter(s -> s.getFullName() != null)
                        .collect(Collectors.groupingBy(s -> s.getFullName().trim()));
        var result = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < rows.size(); i++) {
            var row = new LinkedHashMap<>(rows.get(i));
            int line = (int) row.getOrDefault("_line", i + 2);
            String path = text(row, "spacePath", line, true);
            var candidates = spaceIndex.getOrDefault(path, List.of());
            if ("house".equals(type)) {
                candidates = candidates.stream()
                        .filter(space -> row.get("_sheet").equals(ArchiveExcelService.profileLabel(space))).toList();
            }
            var space = unique(candidates, line, "spacePath", path);
            row.put("spaceId", space.getSpaceId());
            if (!"house".equals(type)) {
                String field = "person".equals(type) ? "personName" : "companyName";
                String name = text(row, field, line, true);
                row.put("name", name);
                row.put("customerType", type);
            }
            result.add(row);
        }
        return result;
    }

    static <T> T unique(Map<String, List<T>> options, Map<String, Object> row, int line, String key) {
        String value = text(row, key, line, true);
        return unique(options.getOrDefault(value, List.of()), line, key, value);
    }

    private static <T> T unique(List<T> matches, int row, String field, String value) {
        if (matches.size() != 1) {
            String key =
                    "error.property_excel_match_" + (matches.isEmpty() ? "missing" : "ambiguous");
            throw new BusinessException.NoStackTrace(key, key, 400, row, header(field), value);
        }
        return matches.get(0);
    }
}
