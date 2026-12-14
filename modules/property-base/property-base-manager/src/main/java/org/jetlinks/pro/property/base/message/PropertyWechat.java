package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.message.MessageAccess.Actor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.*;

/** 微信只向固定官方地址请求。密钥由部署方按租户、AppID 注入，不能通过业务接口读写。 */
@Component
@RequiredArgsConstructor
class PropertyWechat {
    private final Environment env;
    private final WebClient client = WebClient.create("https://api.weixin.qq.com");

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Response(@JsonProperty("access_token") String token, Integer errcode, String msgid) {}

    private Mono<Response> request(String path, String token, Object body) {
        return client.post()
                .uri(
                        b -> {
                            b.path("/cgi-bin/" + path);
                            if (token != null) b.queryParam("access_token", token);
                            return b.build();
                        })
                .bodyValue(body)
                .retrieve()
                .bodyToMono(String.class)
                .map(this::parse)
                .timeout(Duration.ofSeconds(10))
                .filter(r -> r.errcode() == null || r.errcode() == 0)
                .switchIfEmpty(Mono.error(new IllegalStateException()))
                .onErrorMap(
                        e -> new BusinessException.NoStackTrace("error.property_msg_wechat", 502));
    }

    private Response parse(String body) {
        try {
            return MAPPER.readValue(body,Response.class);
        } catch(com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid WeChat response");
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    Mono<String> token(Actor a, Account account) {
        String secret =
                env.getProperty(
                        "property.wechat." + a.tenant() + "." + account.appId() + ".secret");
        check(text(secret), "secret");
        return request(
                        "stable_token",
                        null,
                        Map.of(
                                "grant_type",
                                "client_credential",
                                "appid",
                                account.appId(),
                                "secret",
                                secret,
                                "force_refresh",
                                false))
                .mapNotNull(Response::token)
                .filter(MessageModels::text)
                .switchIfEmpty(
                        Mono.error(
                                new BusinessException.NoStackTrace(
                                        "error.property_msg_wechat", 502)));
    }

    Mono<Void> publish(Actor a, Account account) {
        account(account);
        check(account.menus() != null && !account.menus().isEmpty(), "menu");
        var buttons =
                account.menus().stream()
                        .map(
                                m -> {
                                    var b = new LinkedHashMap<String, String>();
                                    b.put("name", m.name());
                                    b.put("type", m.type());
                                    if ("click".equals(m.type())) b.put("key", m.key());
                                    else b.put("url", m.url());
                                    if ("miniprogram".equals(m.type())) {
                                        b.put("appid", m.appid());
                                        b.put("pagepath", m.pagepath());
                                    }
                                    return b;
                                })
                        .toList();
        return token(a, account)
                .flatMap(t -> request("menu/create", t, Map.of("button", buttons)))
                .doOnNext(r -> check(Integer.valueOf(0).equals(r.errcode()), "wechat"))
                .then();
    }

    Mono<String> send(
            String token, String openId, Template template, Map<String, String> variables) {
        var data = new HashMap<String, Object>();
        template.mapping().forEach((k, v) -> data.put(k, Map.of("value", variables.get(v))));
        return request(
                        "message/template/send",
                        token,
                        Map.of(
                                "touser",
                                openId,
                                "template_id",
                                template.wxTemplate(),
                                "data",
                                data))
                .mapNotNull(Response::msgid)
                .switchIfEmpty(Mono.error(new IllegalStateException()));
    }
}
