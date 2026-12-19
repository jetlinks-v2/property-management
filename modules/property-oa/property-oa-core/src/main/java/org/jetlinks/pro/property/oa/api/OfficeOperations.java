package org.jetlinks.pro.property.oa.api;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Map;

/**
 * 统一物业进程中的 OA 对接接口。调用方传递当前租户和认证上下文。
 * 仓库保留原单并以单据号作为幂等键，仅在 approved 后执行自己的库存事务。
 * @since 2.20.0
 */
public interface OfficeOperations {
    record Bill(String company, String project, String kind, String reference, Map<String,String> values) {}
    record State(String id, String reference, String status) {}
    record Schedule(String project, String employee, String day, String start, String end) {}
    /** 只包含业务标识，消费方按事件 ID 去重，按权限回查最新状态。 */
    record Notice(String id, String tenant, String company, String project, String type, String key) {}
    Mono<State> submit(Bill bill);
    Mono<State> status(String company, String id);
    Mono<State> revoke(String company, String id);
    Flux<Schedule> schedules(String company, String project, String from, String to);
}
