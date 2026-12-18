package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;
import static org.jetlinks.pro.property.base.message.PropertyMessages.*;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.jetlinks.pro.property.base.entity.MessageDelivery;
import org.jetlinks.pro.property.base.entity.MessageEntry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import reactor.core.publisher.*;

import java.time.Duration;
import java.util.*;

@Slf4j
@Component
@RequiredArgsConstructor
class MessageWorker {
    private final MessageAccess access;
    private final MessageStore store;
    private final PropertyMessages messages;
    private final MessageChannels channels;

    /** 条件更新抢占，重启时不自动重投已进入发送阶段的批次，避免重复扣费。 */
    @Scheduled(fixedDelayString = "${property.messages.delay:5000}")
    public Mono<Void> poll() {
        return Mono.defer(
                () ->
                        store.rows
                                .createQuery()
                                .where("deleted", false)
                                .in("kind", List.of("batch", "plan"))
                                .in("status", List.of("waiting", "enabled", "running"))
                                .lte("nextTime", System.currentTimeMillis())
                                .orderBy(
                                        org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder
                                                .asc("nextTime"))
                                .fetch()
                                .take(30)
                                .collectList()
                                .flatMapMany(Flux::fromIterable)
                                .concatMap(
                                        row ->
                                                run(row).onErrorResume(
                                                                e -> {
                                                                    log.warn(
                                                                            "Message claim/update"
                                                                                + " failed {} {}",
                                                                            row.getId(),
                                                                            e.getClass()
                                                                                    .getSimpleName());
                                                                    return Mono.empty();
                                                                }))
                                .then());
    }

    Mono<Void> run(MessageEntry row) {
        long due = row.getNextTime();
        if ("running".equals(row.getStatus())) return finish(row, "unknown", "interrupted");
        row.setStatus("running");
        row.setNextTime(System.currentTimeMillis() + Duration.ofHours(2).toMillis());
        return store.update(row)
                .flatMap(
                        claimed ->
                                access.resume(
                                                claimed,
                                                () ->
                                                        access.require(
                                                                        row.getProjectId(),
                                                                        "property-message",
                                                                        "send")
                                                                .flatMap(a -> execute(row, due, a)))
                                        .onErrorResume(e -> failed(row, e)));
    }

    private Mono<Void> execute(MessageEntry row, long due, MessageAccess.Actor actor) {
        check(
                actor.app().equals(row.getApplicationId())
                        && actor.tenant().equals(row.getTenantId()),
                "invalid");
        if ("plan".equals(row.getKind())) {
            var p = store.read(row, Plan.class);
            var request =
                    new PropertyMessage(
                            actor.project(),
                            "plan:" + row.getId() + ":" + due,
                            p.templateId(),
                            p.channels(),
                            List.of(),
                            p.variables(),
                            null);
            return messages.enqueue(request, true)
                    .flatMap(
                            receipt -> {
                                row.setNextTime(next(p, System.currentTimeMillis()));
                                row.setStatus("enabled");
                                return store.update(row).then();
                            });
        }
        var batch = store.read(row, Batch.class);
        var req = batch.request();
        return messages.prepare(actor, req, req.businessId().startsWith("plan:"))
                .flatMap(
                        p -> {
                            check(
                                    batch.templateVersion().equals(p.version().toString()),
                                    "conflict");
                            row.setRecipients(p.rows().size());
                            row.setSmsCount(p.smsCount());
                            if (p.rows().isEmpty()) return finish(row, "skipped", null);
                            var deliveries = Flux.fromIterable(p.rows())
                                    .concatMap(
                                            item ->
                                                    Flux.fromIterable(req.channels())
                                                            .concatMap(
                                                                    ch ->
                                                                            deliver(
                                                                                    row, p, item,
                                                                                    ch)))
                                    .collectList()
                                    .flatMap(status -> finish(row, outcome(status), null));
                            var sms = p.routes().sms();
                            return sms == null ? deliveries : sms.withClient(deliveries);
                        });
    }

    static String outcome(List<String> statuses) {
        if (statuses.isEmpty()) return "skipped";
        int accepted = Collections.frequency(statuses, "submitted");
        if (accepted == statuses.size()) return "submitted";
        if (accepted > 0) return "partial";
        return statuses.contains("unknown") ? "unknown" : "failed";
    }

    private Mono<Void> failed(MessageEntry row, Throwable e) {
        log.warn("Message job failed {} {}", row.getId(), e.getClass().getSimpleName());
        String reason =
                e.getMessage() != null
                                && e.getMessage().matches("error[.]property_msg_[a-z_]{1,50}")
                        ? e.getMessage().substring("error.property_msg_".length())
                        : "permission_or_provider";
        return finish(row, "failed", reason);
    }

    private Mono<Void> finish(MessageEntry r, String status, String reason) {
        r.setStatus(status);
        r.setReason(reason);
        r.setNextTime(null);
        return store.update(r).then();
    }

    private Mono<String> deliver(MessageEntry row, Prepared p, Rendered item, String channel) {
        var d = new MessageDelivery();
        var h = item.target().display();
        d.setId(UUID.randomUUID().toString());
        d.setBatchId(row.getId());
        d.setSpaceId(h.spaceId());
        d.setHouse(h.house());
        d.setCustomerName(h.name());
        d.setPhone(h.phone());
        d.setChannel(channel);
        d.setContent("sms".equals(channel) ? item.smsContent() : item.content());
        d.setUnits("sms".equals(channel) ? segments(d.getContent()) : 0);
        d.setCreateTime(System.currentTimeMillis());
        d.setStatus("unknown");
        return store.deliveries
                .insert(d)
                .then(
                        Mono.defer(
                                        () ->
                                                channels.submit(
                                                        row, d,
                                                        item.target(),
                                                        p.routes(),
                                                        p.template(),
                                                        item.variables()))
                                .timeout(Duration.ofSeconds(25))
                                .switchIfEmpty(Mono.error(new IllegalStateException()))
                                .doOnNext(
                                        ref -> {
                                            d.setReference(ref);
                                            d.setStatus("submitted");
                                        })
                                .onErrorResume(
                                        e -> {
                                            d.setStatus(
                                                    e
                                                                    instanceof
                                                                    org.hswebframework.web.exception
                                                                            .BusinessException
                                                            ? "failed"
                                                            : "unknown");
                                            return Mono.just("provider_error");
                                        }))
                .flatMap(
                        ref ->
                                store.deliveries
                                        .createUpdate()
                                        .set("status", d.getStatus())
                                        .set("reference", ref)
                                        .where("id", d.getId())
                                        .execute()
                                        .thenReturn(d.getStatus()));
    }
}
