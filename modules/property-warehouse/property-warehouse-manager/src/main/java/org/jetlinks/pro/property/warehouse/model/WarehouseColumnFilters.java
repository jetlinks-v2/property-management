package org.jetlinks.pro.property.warehouse.model;

import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.Set;

public final class WarehouseColumnFilters {
    private WarehouseColumnFilters() {
    }

    public static void contains(QueryParamEntity query, Map<String, String> params, Set<String> columns) {
        columns.forEach(column -> {
            String value = pattern(params.get(column));
            if (value != null) query.and(column, "like", value);
        });
    }

    public static String pattern(String value) {
        if (!StringUtils.hasText(value)) return null;
        return "%" + value.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
