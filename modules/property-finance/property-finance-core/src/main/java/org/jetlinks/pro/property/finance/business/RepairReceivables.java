package org.jetlinks.pro.property.finance.business;

import org.jetlinks.pro.property.finance.business.BusinessReceivables.*;
import reactor.core.publisher.Mono;

/** 本地收费接口。沿用调用人的项目、房屋权限以及物业数据库事务。 */
public interface RepairReceivables {
    Mono<Preview> previewRepair(String project, Input input);
    Mono<Bill> createRepair(String project, Submission submission);
    Mono<Status> repairStatus(String project, String orderId, String requestId);
}
