package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;

import lombok.RequiredArgsConstructor;

import org.jetlinks.pro.property.base.entity.MessageEntry;
import org.jetlinks.pro.property.base.message.MessageAccess.Actor;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import reactor.core.publisher.*;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class MessageSettings {
    private final MessageStore store;
    private final SmsCredentials smsCredentials;
    private final ArchiveScope scope;
    private final MessageAudience audience;
    private final org.jetlinks.pro.io.file.FileManager files;

    private Class<?> type(String kind) {
        return switch (kind) {
            case "account" -> Account.class;
            case "template" -> Template.class;
            case "plan" -> Plan.class;
            case "banner" -> Banner.class;
            case "contact" -> Contact.class;
            default -> throw ArchiveScope.error("invalid", 400);
        };
    }

    Flux<View> list(Actor a, String kind) {
        var type = type(kind);
        var list = store.list(a, kind).map(r -> new View(r, store.read(r, type)));
        if ("banner".equals(kind)) return ProjectBanners.settings(store, a);
        if (!"contact".equals(kind)) return list;
        return audience.owners(a)
                .map(h -> h.customerId())
                .collect(Collectors.toSet())
                .flatMapMany(
                        ids -> list.filter(v -> ids.contains(((Contact) v.data()).customerId())));
    }

    @Transactional
    public Mono<MessageEntry> save(Actor actor, String kind, Edit edit) {
        check(edit.data() != null && edit.data().isObject(), "invalid");
        Object data;
        try {
            data = store.json.convertValue(edit.data(), type(kind));
        } catch (IllegalArgumentException ex) {
            throw ArchiveScope.error("invalid_query", 400);
        }
        var row = store.create(actor, kind, edit.data().path("name").asText(), data);
        if (!edit.enabled()) row.setStatus("disabled");
        return scope.lock(actor.project())
                .then(Mono.defer(() -> validate(actor, edit, data, row)))
                .then(Mono.defer(() -> persist(actor, edit, data, row)));
    }

    private Mono<MessageEntry> persist(Actor a, Edit edit, Object data, MessageEntry row) {
        if (data instanceof Banner && ProjectBanners.isDefault(edit.id(), edit.version())) {
            row.setId(MessageStore.key(a, "banner", edit.id()));
            return store.rows.insert(row).thenReturn(row);
        }
        if (!text(edit.id())) {
            if (data instanceof Account account) saveCredentials(a, edit, account, row, null);
            return store.rows.insert(row).thenReturn(row);
        }
        return store.get(a, row.getKind(), edit.id())
                .flatMap(
                        old -> {
                            check(
                                    !"running".equals(old.getStatus())
                                            && old.getVersion().equals(edit.version()),
                                    "conflict");
                            if (data instanceof Contact c)
                                check(
                                        store.read(old, Contact.class)
                                                .customerId()
                                                .equals(c.customerId()),
                                        "recipient");
                            if (data instanceof Account account)
                                saveCredentials(a, edit, account, row, old);
                            row.setId(old.getId());
                            row.setVersion(old.getVersion());
                            row.setCreateTime(old.getCreateTime());
                            return store.update(row);
                        });
    }

    // 只将密文附加到存储快照，列表由 Account 白名单反序列化，密钥不会进入响应。
    private void saveCredentials(Actor actor, Edit edit, Account account, MessageEntry row, MessageEntry old) {
        if (!"sms".equals(account.type())) return;
        var input = edit.data().path("accessKeySecret");
        check(input.isMissingNode() || input.isNull() || input.isTextual(), "sms_secret");
        String secret = input.asText("");
        String encrypted;
        if (text(secret)) {
            check(secret.equals(secret.trim()) && secret.length() <= 256, "sms_secret");
            encrypted = smsCredentials.encrypt(actor, account.accessKeyId(), secret);
        } else {
            check(old != null, "sms_secret");
            var previous = store.read(old, Account.class);
            check("sms".equals(previous.type()) && account.accessKeyId().equals(previous.accessKeyId()), "sms_secret");
            encrypted = store.read(old, com.fasterxml.jackson.databind.JsonNode.class)
                    .path("encryptedSecret").asText("");
            check(text(encrypted), "sms_secret");
        }
        com.fasterxml.jackson.databind.node.ObjectNode payload = store.json.valueToTree(account);
        payload.put("encryptedSecret", encrypted);
        row.setPayload(store.encode(payload));
    }

    private Mono<Void> validate(Actor a, Edit edit, Object data, MessageEntry row) {
        if (data instanceof Template t) template(t);
        if (data instanceof Account c) {
            account(c);
            if (edit.enabled())
                return store.list(a, "account")
                        .filter(
                                r ->
                                        !r.getId().equals(edit.id())
                                                && "enabled".equals(r.getStatus()))
                        .any(r -> store.read(r, Account.class).type().equals(c.type()))
                        .doOnNext(duplicate -> check(!duplicate, "duplicate"))
                        .then();
        }
        if (data instanceof Contact c) return validateContact(a, edit, c);
        if (data instanceof Banner b) {
            var valid = validateBanner(b);
            if (!"activity".equals(b.target())) return valid;
            return valid.then(store.list(a, "banner")
                    .filter(old -> !old.getId().equals(edit.id()))
                    .any(old -> b.activityId().equals(store.read(old, Banner.class).activityId()))
                    .doOnNext(duplicate -> check(!duplicate, "banner_duplicate")).then());
        }
        if (data instanceof Plan p) {
            if (!edit.enabled()) return validatePlan(a, edit, p, row);
            return scope.authenticated().doOnNext(auth -> {
                if(!auth.hasPermission("property-message","send"))
                    throw new org.hswebframework.web.authorization.exception.AccessDenyException();
            }).then(validatePlan(a, edit, p, row));
        }
        return Mono.empty();
    }

    private Mono<Void> validateContact(Actor a, Edit edit, Contact c) {
        check(text(c.customerId()), "invalid");
        if (text(c.birthday())) {
            try {
                check(!LocalDate.parse(c.birthday()).isAfter(LocalDate.now(ZONE)), "invalid");
            } catch (java.time.DateTimeException ex) {
                throw ArchiveScope.error("invalid_query", 400);
            }
        }
        check(
                !text(c.openId()) || c.openId().matches("[A-Za-z0-9_-]{10,64}") && text(c.appId()),
                "wechat");
        var duplicate =
                store.list(a, "contact")
                        .filter(r -> !r.getId().equals(edit.id()))
                        .map(r -> store.read(r, Contact.class))
                        .any(
                                old ->
                                        old.customerId().equals(c.customerId())
                                                || text(c.openId())
                                                        && c.openId().equals(old.openId())
                                                        && c.appId().equals(old.appId()));
        return audience.owners(a)
                .any(h -> h.customerId().equals(c.customerId()))
                .doOnNext(found -> check(found, "recipient"))
                .then(duplicate.doOnNext(taken -> check(!taken, "duplicate")))
                .then();
    }

    private Mono<Void> validateBanner(Banner b) {
        ProjectBanners.validate(b);
        if (!ProjectBanners.custom(b)) return Mono.empty();
        if (https(b.image())) return Mono.empty();
        check(text(b.image()) && b.image().matches("[a-zA-Z0-9_-]{1,64}"), "banner");
        return org.jetlinks.pro.assets.AssetsHolder.assertPermission(
                        org.jetlinks.pro.assets.AssetType.of("file"),
                        b.image(),
                        org.jetlinks.pro.assets.crud.CrudAssetPermission.read)
                .then(files.getFile(b.image()))
                .filter(
                        f ->
                                f.getLength() > 0
                                        && f.getLength() <= 5 * 1024 * 1024
                                        && Set.of("image/png", "image/jpeg", "image/webp")
                                                .contains(f.mediaType().toString()))
                .switchIfEmpty(
                        Mono.error(
                                new org.hswebframework.web.exception.BusinessException.NoStackTrace(
                                        "error.property_msg_banner", 400)))
                .then();
    }

    private Mono<Void> validatePlan(Actor a, Edit edit, Plan p, MessageEntry row) {
        channels(p.channels());
        long due = next(p, System.currentTimeMillis());
        if (edit.enabled()) row.setNextTime(due);
        return store.get(a, "template", p.templateId())
                .doOnNext(
                        r -> {
                            var t = store.read(r, Template.class);
                        check(!p.channels().contains("sms") || !SmsTrial.CODE.equals(t.smsTemplate()), "sms_trial_single");
                            var variables = new HashMap<String, String>();
                            FACTS.forEach(key -> variables.put(key, "-"));
                            if (p.variables() != null)
                                p.variables()
                                        .forEach(
                                                (key, value) -> {
                                                    check(
                                                            INPUTS.contains(key)
                                                                    && text(value)
                                                                    && value.length() <= 300,
                                                            "variable");
                                                    variables.put(key, value);
                                                });
                            render(t.content(), variables);
                            if (t.mapping() != null)
                                t.mapping()
                                        .values()
                                        .forEach(k -> check(text(variables.get(k)), "variable"));
                            check(
                                    !"activity".equals(t.scene())
                                            && t.channels().containsAll(p.channels())
                                            && (!edit.enabled() || "enabled".equals(r.getStatus())),
                                    "template");
                        })
                .then();
    }

    @Transactional
    public Mono<Void> remove(Actor a, String kind, String id, long version) {
        type(kind);
        if ("banner".equals(kind) && ProjectBanners.isDefault(id, version)) {
            var row = ProjectBanners.placeholder(store, a, id);
            row.setId(MessageStore.key(a, kind, id));
            row.setVersion(0L);
            row.setDeleted(true);
            row.setDeletedTime(System.currentTimeMillis());
            return scope.lock(a.project()).then(store.rows.insert(row)).then();
        }
        return scope.lock(a.project())
                .then(store.get(a, kind, id))
                .flatMap(
                        r -> {
                            check(
                                    !"running".equals(r.getStatus()) && r.getVersion() == version,
                                    "conflict");
                            if ("account".equals(kind)) r.setPayload(store.encode(store.read(r, Account.class)));
                            r.setDeleted(true);
                            r.setModifierId(a.user());
                            r.setModifierName(a.name());
                            Mono<Void> validate = Mono.empty();
                            if ("template".equals(kind))
                                validate =
                                        store.list(a, "plan")
                                                .any(
                                                        p ->
                                                                store.read(p, Plan.class)
                                                                        .templateId()
                                                                        .equals(id))
                                                .doOnNext(used -> check(!used, "used"))
                                                .then();
                            if ("contact".equals(kind))
                                validate =
                                        audience.owners(a)
                                                .any(
                                                        h ->
                                                                h.customerId()
                                                                        .equals(
                                                                                store.read(
                                                                                                r,
                                                                                                Contact
                                                                                                        .class)
                                                                                        .customerId()))
                                                .doOnNext(found -> check(found, "recipient"))
                                                .then();
                            return validate.then(store.update(r)).then();
                        });
    }
}
