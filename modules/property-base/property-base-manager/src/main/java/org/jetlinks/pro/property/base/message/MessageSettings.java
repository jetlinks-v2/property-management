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
        if (!text(edit.id())) return store.rows.insert(row).thenReturn(row);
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
                            row.setId(old.getId());
                            row.setVersion(old.getVersion());
                            row.setCreateTime(old.getCreateTime());
                            return store.update(row);
                        });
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
        if (data instanceof Banner b) return validateBanner(b);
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
        check(b.end() == null || b.start() == null || b.end() > b.start(), "banner");
        check(
                "none".equals(b.target())
                        || "web".equals(b.target()) && https(b.url())
                        || "app".equals(b.target())
                                && text(b.url())
                                && b.url().matches("/[a-zA-Z0-9_-][a-zA-Z0-9_/?=&-]*"),
                "banner");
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
        return scope.lock(a.project())
                .then(store.get(a, kind, id))
                .flatMap(
                        r -> {
                            check(
                                    !"running".equals(r.getStatus()) && r.getVersion() == version,
                                    "conflict");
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
