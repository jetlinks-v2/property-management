package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.authorization.annotation.Authorize;
import org.jetlinks.core.annotation.command.CommandHandler;
import org.jetlinks.pro.annotation.command.CommandService;
import org.jetlinks.pro.property.base.command.SendPropertyMessageCommand;
import org.jetlinks.pro.property.base.message.MessageAccess.Actor;
import org.jetlinks.pro.property.base.message.MessageAudience.Target;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import reactor.core.publisher.*;

import java.util.*;

@Component
@RequiredArgsConstructor
@CommandService(id = SendPropertyMessageCommand.SERVICE_ID, name = "物业消息服务")
public class PropertyMessages {
    private final MessageAccess access;
    private final MessageStore store;
    private final MessageAudience audience;
    private final MessageChannels channels;
    private final ArchiveScope scope;

    record Rendered(Target target, Map<String, String> variables, String content, String smsContent) {}

    record Prepared(
            List<Rendered> rows,
            MessageChannels.Routes routes,
            Template template,
            Long version,
            int smsCount,
            boolean appSelected) {
        boolean trial() {
            return routes.sms() != null && SmsTrial.CODE.equals(template.smsTemplate());
        }

        Preview preview() {
            if (trial()) {
                var item = rows.get(0);
                var examples = new ArrayList<String>();
                examples.add("短信（" + item.target().display().phone() + "） " + item.smsContent());
                if (appSelected) examples.add("APP 站内信 " + item.content());
                return new Preview(1, smsCount, examples);
            }
            return new Preview(
                    rows.size(), smsCount, rows.stream().limit(3).map(Rendered::content).toList());
        }
    }

    @Authorize
    @CommandHandler(name = "发送物业消息", description = "按授权项目和业务号幂等受理，返回批次号")
    @Transactional
    public Mono<PropertyMessage.Receipt> send(SendPropertyMessageCommand command) {
        return enqueue(command.getRequest(), false);
    }

    @Transactional
    public Mono<PropertyMessage.Receipt> enqueue(PropertyMessage request, boolean recurring) {
        check(
                request != null
                        && text(request.businessId())
                        && request.businessId().length() <= 128
                        && (recurring || !request.businessId().startsWith("plan:")),
                "invalid");
        return access.require(request.projectId(), "property-message", "send")
                .flatMap(actor -> accept(actor, request, recurring))
                .map(
                        row ->
                                new PropertyMessage.Receipt(
                                        row.getId(), row.getStatus(), row.getRecipients()));
    }

    private Mono<org.jetlinks.pro.property.base.entity.MessageEntry> accept(
            Actor actor, PropertyMessage request, boolean recurring) {
        String id = MessageStore.key(actor, "batch", request.businessId());
        return scope.lock(actor.project())
                .then(store.find(actor, "batch", id))
                .doOnNext(
                        old ->
                                check(
                                        store.read(old, Batch.class).request().equals(request),
                                        "conflict"))
                .switchIfEmpty(
                        Mono.defer(
                                () -> {
                                    check(
                                            request.sendAt() == null
                                                    || request.sendAt()
                                                            > System.currentTimeMillis(),
                                            "schedule");
                                    return prepare(actor, request, recurring)
                                            .flatMap(
                                                    p -> {
                                                        if (p.trial()) SmsTrial.reserve("phone:" + p.rows().get(0).target()
                                                                .telephone().replaceFirst("^\\+?86", ""));
                                                        var payload =
                                                                new Batch(
                                                                        request,
                                                                        p.template(),
                                                                        p.version().toString());
                                                        var row =
                                                                store.create(
                                                                        actor,
                                                                        "batch",
                                                                        p.template().name(),
                                                                        payload);
                                                        row.setId(id);
                                                        row.setScene(p.template().scene());
                                                        row.setChannels(String.join(",",request.channels()));
                                                        row.setRecipients(p.rows().size());
                                                        row.setSmsCount(p.smsCount());
                                                        row.setStatus(
                                                                p.rows().isEmpty()
                                                                        ? "skipped"
                                                                        : "waiting");
                                                        row.setNextTime(
                                                                request.sendAt() == null
                                                                        ? System.currentTimeMillis()
                                                                        : request.sendAt());
                                                        return store.rows
                                                                .insert(row)
                                                                .thenReturn(row);
                                                    });
                                }));
    }

    Mono<Prepared> prepare(Actor actor, PropertyMessage req, boolean recurring) {
        channels(req.channels());
        check(recurring || req.relationIds() != null && !req.relationIds().isEmpty(), "recipient");
        return store.get(actor, "template", req.templateId())
                .flatMap(
                        r -> {
                            var t = store.read(r, Template.class);
                            check(
                                    "enabled".equals(r.getStatus())
                                            && t.channels().containsAll(req.channels()),
                                    "template");
                            if (req.channels().contains("sms")) {
                                template(t);
                                if (SmsTrial.CODE.equals(t.smsTemplate())) SmsTrial.validateRequest(req, recurring);
                            }
                            return channels.routes(actor, req.channels())
                                    .flatMap(
                                            routes ->
                                                    audience.resolve(actor, t.scene(), recurring)
                                                            .map(
                                                                    all ->
                                                                            renderBatch(
                                                                                    actor,
                                                                                    req,
                                                                                    recurring,
                                                                                    t,
                                                                                    r.getVersion(),
                                                                                    routes,
                                                                                    all)));
                        });
    }

    private Prepared renderBatch(
            Actor actor,
            PropertyMessage req,
            boolean recurring,
            Template t,
            long version,
            MessageChannels.Routes routes,
            List<Target> all) {
        Set<String> ids = recurring ? Set.of() : new HashSet<>(req.relationIds());
        check(recurring || ids.size() == req.relationIds().size(), "recipient");
        var selected =
                all.stream()
                        .filter(x -> recurring || ids.contains(x.display().relationId()))
                        .toList();
        check(recurring || selected.size() == ids.size(), "recipient");
        boolean trial = req.channels().contains("sms") && SmsTrial.CODE.equals(t.smsTemplate());
        if (trial) check(SmsTrial.SIGN.equals(routes.sms().signName()), "sms_trial_sign");
        var unique = new HashSet<String>();
        var rows = new ArrayList<Rendered>();
        int units = 0;
        boolean perHouse =
                "debt".equals(t.scene())
                        || t.content().contains("{{房号}}")
                        || t.mapping() != null && t.mapping().containsValue("房号");
        for (var target : selected) {
            if (!perHouse && !unique.add(target.display().customerId())) continue;
            var vars = target.values(actor, req.variables());
            MessageChannels.validate(target, routes, t, req.channels(), vars);
            String body = trial && !req.channels().contains("app") ? SmsTrial.EXAMPLE : render(t.content(), vars);
            String smsBody = trial ? SmsTrial.EXAMPLE : body;
            if (req.channels().contains("sms")) units += segments(smsBody);
            rows.add(new Rendered(target, vars, body, smsBody));
        }
        return new Prepared(rows, routes, t, version, units, req.channels().contains("app"));
    }
}
