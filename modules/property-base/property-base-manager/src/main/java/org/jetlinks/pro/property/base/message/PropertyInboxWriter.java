package org.jetlinks.pro.property.base.message;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jetlinks.pro.property.base.entity.PropertyInboxMessage;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
class PropertyInboxWriter implements PropertyInbox {
    private final PropertyInboxStore store;

    static PropertyInboxMessage row(Letter letter, String receiver) {
        if (letter == null || letter.scope() == null || receiver == null || letter.receiverType() == null
                || letter.category() == null) throw new IllegalArgumentException("incomplete inbox message");
        var scope = letter.scope();
        if (!Set.of("owner", "employee").contains(letter.receiverType())
                || !Set.of("todo", "alert", "notice").contains(letter.category()))
            throw new IllegalArgumentException("receiverType/category");
        var keys = java.util.Arrays.asList(scope.tenantId(), scope.applicationId(), scope.projectId(), letter.receiverType(),
                receiver, letter.module(), letter.eventId());
        if (keys.stream().anyMatch(key -> key == null || key.isBlank() || key.indexOf(0) >= 0)
                || letter.title() == null || letter.title().isBlank() || letter.content() == null || letter.content().isBlank())
            throw new IllegalArgumentException("incomplete inbox message");
        if (keys.subList(0,6).stream().anyMatch(key -> key.length() > 64) || letter.eventId().length() > 256
                || letter.title().length() > 256 || letter.content().length() > 8000
                || (letter.spaceId() != null && letter.spaceId().length() > 64)
                || (letter.businessType() != null && letter.businessType().length() > 64)
                || (letter.businessId() != null && letter.businessId().length() > 128)
                || (letter.assetId() != null && letter.assetId().length() > 256))
            throw new IllegalArgumentException("inbox field too long");
        var message = new PropertyInboxMessage();
        message.setId(UUID.nameUUIDFromBytes(String.join("\0", keys).getBytes(StandardCharsets.UTF_8)).toString());
        message.setTenantId(scope.tenantId());
        message.setApplicationId(scope.applicationId());
        message.setProjectId(scope.projectId());
        message.setReceiverType(letter.receiverType());
        message.setReceiverId(receiver);
        message.setModule(letter.module());
        message.setCategory(letter.category());
        message.setEventId(letter.eventId());
        message.setTitle(letter.title());
        message.setContent(letter.content());
        message.setBusinessType(letter.businessType());
        message.setBusinessId(letter.businessId());
        message.setAssetId(letter.assetId());
        message.setSpaceId(letter.spaceId());
        message.setCreateTime(letter.createTime() == null ? System.currentTimeMillis() : letter.createTime());
        return message;
    }

    @Override
    public Mono<String> send(Letter letter, String receiverId) {
        return Mono.defer(() -> {
            var item = row(letter, receiverId);
            return store.findById(item.getId())
                    .switchIfEmpty(Mono.defer(() -> store.insert(item).thenReturn(item))
                            .onErrorResume(PropertyInboxWriter::duplicate, e -> store.findById(item.getId())
                                    .switchIfEmpty(Mono.error(e))))
                    .map(PropertyInboxMessage::getId);
        });
    }

    private static boolean duplicate(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof org.springframework.dao.DuplicateKeyException
                    || e instanceof org.hswebframework.ezorm.rdb.exception.DuplicateKeyException) return true;
        }
        return false;
    }
}
