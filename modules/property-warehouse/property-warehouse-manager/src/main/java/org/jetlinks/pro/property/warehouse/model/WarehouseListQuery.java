package org.jetlinks.pro.property.warehouse.model;

import org.hswebframework.web.api.crud.entity.QueryParamEntity;

public record WarehouseListQuery(String projectId, String keyword, String warehouseId,
                                 String materialId, String status, String categoryId, String direction,
                                 int pageIndex, int pageSize) {
    public QueryParamEntity page() {
        var query = new QueryParamEntity();
        query.setPageIndex(Math.max(0, pageIndex));
        query.setPageSize(Math.max(1, Math.min(100, pageSize)));
        return query;
    }

    public boolean hasKeyword() {
        return keyword != null && !keyword.isBlank();
    }

    public String pattern() {
        return "%" + keyword.trim() + "%";
    }
}
