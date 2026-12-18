package org.jetlinks.pro.property.warehouse.api;

/** 领用来源与仓库单据类型独立，MANUAL 由仓库直接出库时设置。 */
public enum WarehouseIssueSource {
    MANUAL("手工领用"),
    REPAIR("报事报修"),
    MAINTENANCE("设施维保"),
    PATROL("巡检巡更"),
    QUALITY("品质整改"),
    CLEANING("保洁作业"),
    GREENING("绿化养护"),
    OFFICE("办公领用");

    private final String label;

    WarehouseIssueSource(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
