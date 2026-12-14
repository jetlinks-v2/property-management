package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.entity.MessageDelivery;
import org.jetlinks.pro.property.base.entity.MessageEntry;
import org.jetlinks.pro.property.base.message.MessageAccess.Actor;
import org.springframework.stereotype.Component;

import reactor.core.publisher.*;

import java.nio.charset.StandardCharsets;
import java.util.*;

@Component
@RequiredArgsConstructor
class MessageStore {
    final ReactiveRepository<MessageEntry, String> rows;
    final ReactiveRepository<MessageDelivery, String> deliveries;
    final ObjectMapper json;

    String encode(Object obj) {
        try {
            return json.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid message data", e);
        }
    }

    <T> T read(MessageEntry row, Class<T> type) {
        try {
            return json.readValue(row.getPayload(), type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored message", e);
        }
    }

    static String key(Actor actor, String kind, String id) {
        return UUID.nameUUIDFromBytes(
                        String.join("\n", actor.tenant(), actor.app(), actor.project(), kind, id)
                                .getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    Flux<MessageEntry> list(Actor a, String kind) {
        return rows.createQuery()
                .where("projectId", a.project())
                .and("tenantId", a.tenant())
                .and("applicationId", a.app())
                .and("kind", kind)
                .and("deleted", false)
                .orderBy(
                        org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder.desc(
                                "createTime"))
                .fetch();
    }

    Mono<MessageEntry> find(Actor a, String kind, String id) {
        check(text(id), "invalid");
        return rows.findById(id)
                .filter(
                        r ->
                                !r.getDeleted()
                                        && a.project().equals(r.getProjectId())
                                        && a.app().equals(r.getApplicationId())
                                        && a.tenant().equals(r.getTenantId())
                                        && kind.equals(r.getKind()));
    }

    Mono<MessageEntry> get(Actor a, String kind, String id) {
        return find(a, kind, id)
                .switchIfEmpty(
                        Mono.error(
                                new BusinessException.NoStackTrace(
                                        "error.property_msg_missing", 404)));
    }

    MessageEntry create(Actor a, String kind, String name, Object data) {
        check(text(name) && name.length() <= 120, "invalid");
        var r = new MessageEntry();
        r.setId(UUID.randomUUID().toString());
        r.setKind(kind);
        r.setProjectId(a.project());
        r.setTenantId(a.tenant());
        r.setApplicationId(a.app());
        r.setName(name);
        r.setPayload(encode(data));
        check(r.getPayload().length() <= 1000000, "invalid");
        r.setVersion(0L);
        r.setDeleted(false);
        r.setStatus("enabled");
        r.setModifierId(a.user());
        r.setModifierName(a.name());
        r.setCreateTime(System.currentTimeMillis());
        r.setModifyTime(r.getCreateTime());
        return r;
    }

    Mono<MessageEntry> update(MessageEntry row) {
        long version = row.getVersion();
        row.setVersion(version + 1);
        row.setModifyTime(System.currentTimeMillis());
        var u =
                rows.createUpdate()
                        .set("name", row.getName())
                        .set("status", row.getStatus())
                        .set("payload", row.getPayload())
                        .set("version", version + 1)
                        .set("deleted", row.getDeleted())
                        .set("modifyTime", row.getModifyTime())
                        .set("modifierId", row.getModifierId())
                        .set("modifierName", row.getModifierName());
        if (row.getDeleted()) u.set("deletedTime", row.getModifyTime());
        if (row.getNextTime() == null) u.setNull("nextTime");
        else u.set("nextTime", row.getNextTime());
        if (row.getReason() == null) u.setNull("reason");
        else u.set("reason", row.getReason());
        if (row.getSmsCount() != null) u.set("smsCount", row.getSmsCount());
        if (row.getRecipients() != null) u.set("recipients", row.getRecipients());
        return u.where("id", row.getId())
                .and("version", version)
                .and("deleted", false)
                .execute()
                .flatMap(
                        n ->
                                n == 1
                                        ? Mono.just(row)
                                        : Mono.error(
                                                new BusinessException.NoStackTrace(
                                                        "error.property_msg_conflict", 409)));
    }

    Mono<Account> account(Actor a, String type) {
        return list(a, "account")
                .filter(r -> "enabled".equals(r.getStatus()))
                .map(r -> read(r, Account.class))
                .filter(c -> type.equals(c.type()))
                .singleOrEmpty()
                .switchIfEmpty(
                        Mono.error(
                                new BusinessException.NoStackTrace(
                                        "error.property_msg_"
                                                + ("sms".equals(type) ? "sms" : "wechat"),
                                        400)));
    }
}
