package org.jetlinks.pro.property.base.message;

import java.util.Collection;
import java.util.List;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** 仅供服务端调用。业务模块先校验接收人，范围取自已授权的业务记录或发件快照。 */
public interface PropertyInbox {
    record Scope(String tenantId, String applicationId, String projectId) {}
    record Letter(Scope scope, String receiverType, String module, String category, String eventId,
                  String title, String content, String businessType, String businessId,
                  String spaceId, String assetId, Long createTime) {}

    /** 同一范围、模块、事件、接收端和用户仅写一次，重投不重置已读状态。 */
    Mono<String> send(Letter letter, String receiverId);

    default Mono<List<String>> sendBatch(Letter letter, Collection<String> receiverIds) {
        if (receiverIds == null || receiverIds.isEmpty()) return Mono.error(new IllegalArgumentException("receiverIds"));
        return Flux.fromIterable(receiverIds).distinct().concatMap(id -> send(letter, id)).collectList();
    }
}
