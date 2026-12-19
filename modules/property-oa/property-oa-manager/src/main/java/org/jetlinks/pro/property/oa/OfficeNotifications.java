package org.jetlinks.pro.property.oa;

import lombok.RequiredArgsConstructor;
import org.jetlinks.pro.property.oa.api.OfficeOperations.Notice;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.reactive.TransactionSynchronization;
import org.springframework.transaction.reactive.TransactionSynchronizationManager;
import reactor.core.publisher.Mono;
import static org.jetlinks.pro.property.oa.OfficeAccess.Context;

@Component
@RequiredArgsConstructor
class OfficeNotifications {
    private final ApplicationEventPublisher publisher;

    /** 统一进程内的变更提示只在事务成功后发出，消费方以查询接口为准。 */
    Mono<Void> afterCommit(Context c, String project, String type, String key) {
        var event = new Notice(Office.id(), c.actor().tenant(), c.company().id(), project, type, key);
        return TransactionSynchronizationManager.forCurrentTransaction().doOnNext(tx ->
            tx.registerSynchronization(new TransactionSynchronization() {
                @Override public Mono<Void> afterCommit() {
                    return Mono.fromRunnable(() -> publisher.publishEvent(event));
                }
            })).then();
    }
}
