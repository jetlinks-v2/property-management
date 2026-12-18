package org.jetlinks.pro.smartpark.repair.api;

import reactor.core.publisher.Mono;

/** 巡更提供的来源校验。调用时保留巡更应用权限。 */
public interface PatrolRepairSource {
    Mono<Anomaly> authorize(String executionId, boolean transfer);

    record Anomaly(String projectId, String pointName) {}
}
