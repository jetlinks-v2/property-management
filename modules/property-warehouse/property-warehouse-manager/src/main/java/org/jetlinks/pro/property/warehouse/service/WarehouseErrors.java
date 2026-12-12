package org.jetlinks.pro.property.warehouse.service;

import org.hswebframework.web.exception.BusinessException;

public final class WarehouseErrors {
    private WarehouseErrors() {}

    public static BusinessException invalid(String reason) {
        return new BusinessException.NoStackTrace("error.property_warehouse_" + reason, 400);
    }

    public static BusinessException conflict(String reason) {
        return new BusinessException.NoStackTrace("error.property_warehouse_" + reason, 409);
    }

    public static BusinessException missing() {
        return new BusinessException.NoStackTrace("error.property_warehouse_not_found", 404);
    }
}
