package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;

import com.aliyun.auth.credentials.Credential;
import com.aliyun.auth.credentials.provider.StaticCredentialProvider;
import com.aliyun.sdk.service.dysmsapi20170525.AsyncClient;
import com.aliyun.sdk.service.dysmsapi20170525.models.SendSmsRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import darabonba.core.client.ClientOverrideConfiguration;
import darabonba.core.exception.ClientException;
import darabonba.core.policy.retry.RetryPolicy;
import org.hswebframework.web.exception.BusinessException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** 一个投递批次复用一个异步客户端。预览和入队仅校验配置，不创建网络连接。 */
final class AliyunSms {
    private final String signName;
    private final Supplier<AsyncClient> factory;
    private final ObjectMapper json;
    private AsyncClient client;

    AliyunSms(String signName, Supplier<AsyncClient> factory, ObjectMapper json) {
        this.signName = signName;
        this.factory = factory;
        this.json = json;
    }

    String signName() {
        return signName;
    }

    static AsyncClient client(String id, String secret) {
        var credential = Credential.builder().accessKeyId(id).accessKeySecret(secret).build();
        return AsyncClient.builder()
                .region("cn-hangzhou")
                .credentialsProvider(StaticCredentialProvider.create(credential))
                .overrideConfiguration(ClientOverrideConfiguration.create()
                        .setEndpointOverride("dysmsapi.aliyuncs.com")
                        .setProtocol("https")
                        .setConnectTimeout(Duration.ofSeconds(5))
                        .setResponseTimeout(Duration.ofSeconds(15))
                        .setRetryPolicy(RetryPolicy.none()))
                .build();
    }

    <T> Mono<T> withClient(Mono<T> deliveries) {
        // SDK 初始化和关闭涉及线程池及 I/O，移出事件循环。
        return Mono.usingWhen(
                Mono.fromSupplier(factory).subscribeOn(Schedulers.boundedElastic())
                        .doOnDiscard(AsyncClient.class, AsyncClient::close),
                active -> {
                    client = active;
                    return deliveries;
                },
                active -> Mono.fromRunnable(active::close).subscribeOn(Schedulers.boundedElastic()));
    }

    Mono<String> send(String deliveryId, String phone, Template template, Map<String, String> values) {
        var builder = SendSmsRequest.builder()
                .phoneNumbers(phone.replaceFirst("^\\+?86", ""))
                .signName(signName)
                .templateCode(template.smsTemplate())
                .outId(deliveryId);
        if (template.mapping() != null && !template.mapping().isEmpty()) {
            var parameters = new LinkedHashMap<String, String>();
            template.mapping().forEach((field, variable) -> parameters.put(field, values.get(variable)));
            try {
                builder.templateParam(json.writeValueAsString(parameters));
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                return Mono.error(new BusinessException.NoStackTrace("error.property_msg_variable", 400));
            }
        }
        return Mono.fromFuture(() -> client.sendSms(builder.build()))
                .onErrorMap(ClientException.class, e -> e.getStatusCode() != null
                                && e.getStatusCode() >= 400 && e.getStatusCode() < 500
                        ? new BusinessException.NoStackTrace("error.property_msg_sms_rejected", 502) : e)
                .map(response -> {
                    var body = response.getBody();
                    if (body == null || !text(body.getCode())) throw new IllegalStateException();
                    check("OK".equals(body.getCode()), "sms_rejected");
                    return text(body.getBizId()) ? body.getBizId() : deliveryId;
                });
    }
}
