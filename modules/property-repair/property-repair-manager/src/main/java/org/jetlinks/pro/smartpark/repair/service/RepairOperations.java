package org.jetlinks.pro.smartpark.repair.service;

import java.math.BigDecimal;
import java.util.List;

/** 全域运营快照，asOf 为毫秒时间戳，日期按上海自然日。 */
public record RepairOperations(String period, long asOf, Summary summary, List<Project> projects, List<Day> trend) {

    /** 省略周期时按今日统计。项目 ID 只能收窄当前用户的可见项目。 */
    public record Request(String period, List<String> projectIds) {}

    /** completed 为本期新建工单中已完成的数量。百分数沿用普通报表口径，无分母时为 null。 */
    public record Summary(long created, long pending, long timeout, long completed, long abandoned,
                          long ownerEvaluated, long ownerPositive, BigDecimal completionRate,
                          BigDecimal positiveRate) {}

    /** 包含有项目权限但没有可见工单的小区。 */
    public record Project(String projectId, String projectName, long pending, long timeout) {}

    /** 每日完工按实际完成时间统计，包含之前创建、当天完成的工单。 */
    public record Day(String date, long created, long completed) {}
}
