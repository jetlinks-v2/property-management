package org.jetlinks.pro.property.decoration.integration;

import lombok.RequiredArgsConstructor;
import org.jetlinks.pro.property.base.message.PropertyInbox;
import org.jetlinks.pro.property.decoration.entity.DecorationNotificationEntity;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** 只使用装修模块复核后的接收人和业务快照。 */
@Component
@RequiredArgsConstructor
public class DecorationInsideMailSender {
    private final PropertyInbox inbox;

    public Mono<Void> send(DecorationNotificationEntity notice) {
        return inbox.send(command(notice), notice.getUserId()).then();
    }

    public static PropertyInbox.Letter command(DecorationNotificationEntity notice) {
        boolean staff = "staff".equals(notice.getRecipientSide());
        return new PropertyInbox.Letter(
                new PropertyInbox.Scope(notice.getTenantId(), notice.getApplicationId(), notice.getProjectId()),
                staff ? "employee" : "owner", "decoration", staff ? "todo" : "notice", notice.getId(),
                notice.getTitle(), notice.getMessage(), staff ? "decoration_task" : "decoration",
                staff ? notice.getTaskId() : notice.getDecorationId(), null, null, notice.getCreateTime());
    }
}
