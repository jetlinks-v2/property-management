package org.jetlinks.pro.property.warehouse.model;

public enum WarehouseKind {
    IN, OUT, COUNT, TRANSFER, RESTOCK, PURCHASE, RETURN;

    public boolean isImmediate() {
        return this == IN || this == OUT;
    }
}
