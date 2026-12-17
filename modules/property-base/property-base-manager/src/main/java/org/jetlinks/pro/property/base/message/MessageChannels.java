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
import org.springframework.stereotype.Component;

import reactor.core.publisher.Mono;

import java.util.*;

@Component
@RequiredArgsConstructor
class MessageChannels {
    private final MessageStore store;
    private final PropertyWechat wechat;
    private final SmsCredentials credentials;

    record Routes(AliyunSms sms, String appId, Mono<String> token) {}

    Mono<Routes> routes(Actor actor, List<String> channels) {
        Mono<Routes> routes = channels.contains("sms")
                ? store.account(actor, "sms").map(row -> {
                    var account = store.read(row, Account.class);
                    account(account);
                    String encrypted = store.read(row, com.fasterxml.jackson.databind.JsonNode.class)
                            .path("encryptedSecret").asText("");
                    String secret = credentials.decrypt(actor, account.accessKeyId(), encrypted);
                    var sms = new AliyunSms(account.signName(),
                            () -> AliyunSms.client(account.accessKeyId(), secret), store.json);
                    return new Routes(sms, "", Mono.empty());
                })
                : Mono.just(new Routes(null, "", Mono.empty()));
        if (!channels.contains("wx")) return routes;
        return routes.flatMap(current -> store.account(actor, "service")
                .map(row -> store.read(row, Account.class))
                .map(wx -> new Routes(current.sms(), wx.appId(),
                        Mono.defer(() -> wechat.token(actor, wx)).cache())));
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
            case "sms" -> SmsTrial.CODE.equals(template.smsTemplate())
                    ? SmsTrial.submit(routes.sms(), d.getId(), t.telephone())
                    : routes.sms().send(d.getId(), t.telephone(), template, vars);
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
