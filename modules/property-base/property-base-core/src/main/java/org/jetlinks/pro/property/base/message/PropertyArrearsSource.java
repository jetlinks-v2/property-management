package org.jetlinks.pro.property.base.message;

import reactor.core.publisher.Flux;

import java.math.BigDecimal;

/** 同进程财务提供方只暴露当前可读账单，不向基础模块开放应收表。 */
public interface PropertyArrearsSource {
    Flux<Bill> outstanding(String projectId);

    record Bill(
            String customerId,
            String spaceId,
            String relationshipId,
            String period,
            String dueDate,
            BigDecimal amount,
            String subject) {}
}
