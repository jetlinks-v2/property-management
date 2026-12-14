package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;

import lombok.RequiredArgsConstructor;

import org.jetlinks.pro.command.CommandServices;
import org.jetlinks.pro.notify.command.NotifyCommandSupportTypes;
import org.jetlinks.pro.notify.command.SendUserNotificationCommand;
import org.jetlinks.pro.property.base.entity.MessageDelivery;
import org.jetlinks.pro.property.base.message.MessageAccess.Actor;
import org.jetlinks.pro.property.base.message.MessageAudience.Target;
import org.jetlinks.sdk.server.SdkServices;
import org.jetlinks.sdk.server.notify.cmd.*;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Mono;

import java.util.*;

@Component
@RequiredArgsConstructor
class MessageChannels {
    private final MessageStore store;
    private final PropertyWechat wechat;

    record Routes(String sms, String appId, Mono<String> token) {}

    Mono<Routes> routes(Actor a, List<String> channels) {
        Mono<String> sms =
                channels.contains("sms")
                        ? store.account(a, "sms").map(Account::notifierId)
                        : Mono.just("");
        return sms.flatMap(
                id ->
                        channels.contains("wx")
                                ? store.account(a, "service")
                                        .map(
                                                wx ->
                                                        new Routes(
                                                                id,
                                                                wx.appId(),
                                                                Mono.defer(
                                                                                () ->
                                                                                        wechat
                                                                                                .token(
                                                                                                        a,
                                                                                                        wx))
                                                                        .cache()))
                                : Mono.just(new Routes(id, "", Mono.empty())));
    }

    static void validate(
            Target t,
            Routes routes,
            Template template,
            List<String> channels,
            Map<String, String> vars) {
        if (channels.contains("sms"))
            check(t.telephone().matches("(?:\\+?86)?1[3-9]\\d{9}"), "phone");
        if (channels.contains("wx"))
            check(
                    t.contact() != null
                            && routes.appId().equals(t.contact().appId())
                            && text(t.contact().openId()),
                    "openid");
        if (channels.contains("app")) check(text(t.userId()), "recipient");
        if (template.mapping() != null && (channels.contains("wx") || channels.contains("sms")))
            template.mapping().values().forEach(k -> check(text(vars.get(k)), "variable"));
    }

    Mono<String> submit(
            MessageDelivery d,
            Target t,
            Routes routes,
            Template template,
            Map<String, String> vars) {
        return switch (d.getChannel()) {
            case "sms" -> {
                var cmd =
                        new SendNotifyCommand()
                                .withNotifierId(routes.sms())
                                .withTemplateId(template.smsTemplate())
                                .withBizType("property-message")
                                .withBizId(d.getId())
                                .disableRetry();
                if (template.mapping() != null)
                    template.mapping().forEach((k, v) -> cmd.withVariable(k, vars.get(v)));
                cmd.withVariable("phoneNumber", t.telephone())
                        .withVariable("telephone", t.telephone())
                        .withVariable("phone", t.telephone());
                yield CommandServices.getReactive(SdkServices.notifyService)
                        .flatMapMany(s -> s.execute(cmd))
                        .collectList()
                        .map(
                                results -> {
                                    check(
                                            !results.isEmpty()
                                                    && results.stream()
                                                            .allMatch(
                                                                    r ->
                                                                            r.getState()
                                                                                            == NotifyResult
                                                                                                    .STATE_SUCCESS
                                                                                    || r.getState()
                                                                                            == NotifyResult
                                                                                                    .STATE_QUEUED),
                                            "sms");
                                    return Objects.toString(results.get(0).getCallId(), d.getId());
                                });
            }
            case "wx" ->
                    routes.token()
                            .flatMap(
                                    token ->
                                            wechat.send(
                                                    token, t.contact().openId(), template, vars));
            case "app" -> {
                var cmd =
                        new SendUserNotificationCommand()
                                .withUserId(t.userId())
                                .withChannelProvider("inside-mail")
                                .withTopicProvider("property-message")
                                .withTopicName(template.name())
                                .withSubscribeId("property-message")
                                .withCode(template.scene())
                                .withDataId(d.getId())
                                .withNotifyTime(d.getCreateTime())
                                .withMessage(d.getContent())
                                .withDetail(Map.of("batchId", d.getBatchId()));
                yield CommandServices.getReactive(
                                SdkServices.notifyService, NotifyCommandSupportTypes.notification)
                        .filterWhen(s -> s.commandIsSupported(cmd).defaultIfEmpty(false))
                        .switchIfEmpty(Mono.error(new IllegalStateException()))
                        .flatMap(s -> s.execute(cmd).thenReturn(d.getId()));
            }
            default -> Mono.error(new IllegalArgumentException());
        };
    }
}
