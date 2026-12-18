package org.jetlinks.pro.property.base.message;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.entity.PropertyUserEntity;
import org.jetlinks.pro.property.base.message.MessageAccess.Actor;
import org.jetlinks.pro.property.base.message.MessageModels.Template;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.jetlinks.pro.property.base.message.MessageModels.check;

/** 通道测试使用独立随机数。既不创建登录凭据，也不向阿里云传递欠费字段。 */
@Component
@RequiredArgsConstructor
class SmsTrial {
    static final String CODE = "SMS_332695620";
    static final String SIGN = "重庆通邑卫士智慧生活服务";
    static final String EXAMPLE = "【" + SIGN + "】您的验证码为：******，请勿泄露于他人！";
    private static final Template TEMPLATE = new Template("短信试发", "debt", "",
            List.of("sms"), CODE, null, Map.of("code", "code"));
    private final ReactiveRepository<PropertyUserEntity, String> users;
    private final MessageChannels channels;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, Long> DEADLINES = new HashMap<>();

    public record Preview(String phone, String signName, String templateCode) {}

    private record Target(String phone, AliyunSms sms) {
        Preview preview() {
            return new Preview(phone.substring(0, 3) + "****" + phone.substring(7), sms.signName(), CODE);
        }
    }

    private Mono<Target> target(Actor actor) {
        return channels.routes(actor, TEMPLATE.channels()).flatMap(routes -> {
            check(SIGN.equals(routes.sms().signName()), "sms_trial_sign");
            return users.findById(actor.user())
                    .filter(user -> Boolean.FALSE.equals(user.getDeleted())
                            && Byte.valueOf((byte) 1).equals(user.getStatus()))
                    .mapNotNull(PropertyUserEntity::getTelephone)
                    .map(phone -> phone.trim().replaceFirst("^\\+?86", ""))
                    .filter(phone -> phone.matches("1[3-9]\\d{9}"))
                    .switchIfEmpty(Mono.error(new BusinessException.NoStackTrace("error.property_msg_sms_trial_phone", 400)))
                    .map(phone -> new Target(phone, routes.sms()));
        });
    }

    Mono<Preview> preview(Actor actor) {
        return target(actor).map(Target::preview);
    }

    Mono<Preview> send(Actor actor) {
        return target(actor).flatMap(target -> {
            reserve("user:" + actor.user());
            var sms = target.sms();
            return sms.withClient(submit(sms, "trial-" + UUID.randomUUID(), target.phone()))
                    .map(reference -> target.preview())
                    .onErrorMap(e -> !(e instanceof BusinessException),
                            e -> new BusinessException.NoStackTrace("error.property_msg_sms_trial_unknown", 502));
        });
    }

    static Mono<String> submit(AliyunSms sms, String id, String phone) {
        var values = Map.of("code", Integer.toString(100000 + RANDOM.nextInt(900000)));
        return sms.send(id, phone, TEMPLATE, values);
    }

    static void validateRequest(PropertyMessage request, boolean recurring) {
        check(!recurring && request.sendAt() == null && request.relationIds() != null
                && request.relationIds().size() == 1, "sms_trial_single");
    }

    static synchronized void reserve(String key) {
        long now = System.nanoTime();
        DEADLINES.values().removeIf(deadline -> now - deadline >= 0);
        check(DEADLINES.putIfAbsent(key, now + Duration.ofMinutes(1).toNanos()) == null, "sms_trial_limit");
    }
}
