package org.jetlinks.pro.property.base.message;

import com.aliyun.sdk.service.dysmsapi20170525.AsyncClient;
import com.aliyun.sdk.service.dysmsapi20170525.models.SendSmsRequest;
import com.aliyun.sdk.service.dysmsapi20170525.models.SendSmsResponse;
import com.aliyun.sdk.service.dysmsapi20170525.models.SendSmsResponseBody;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.entity.PropertyUserEntity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SmsTrialTest {
    private final MessageAccess.Actor actor = new MessageAccess.Actor("t", "app", "p", "u", "A", "P");
    private final AsyncClient client = mock(AsyncClient.class);
    private final MessageChannels channels = mock(MessageChannels.class);
    private final PropertyUserEntity user = new PropertyUserEntity();
    private final SmsTrial trial;

    @SuppressWarnings("unchecked")
    SmsTrialTest() {
        ReactiveRepository<PropertyUserEntity, String> users = mock(ReactiveRepository.class);
        user.setTelephone("+8613800000001");
        user.setStatus((byte) 1);
        when(users.findById(actor.user())).thenReturn(Mono.just(user));
        configure("重庆通邑卫士智慧生活服务");
        trial = new SmsTrial(users, channels);
    }

    private void configure(String sign) {
        var sms = new AliyunSms(sign, () -> client, new ObjectMapper());
        when(channels.routes(actor, List.of("sms")))
                .thenReturn(Mono.just(new MessageChannels.Routes(sms, "", Mono.empty())));
    }

    @Test
    void previewDoesNotSendAndConfirmedTrialOnlyUsesTheBoundPhoneOnce() throws Exception {
        var expected = new SmsTrial.Preview("138****0001", "重庆通邑卫士智慧生活服务", "SMS_332695620");
        StepVerifier.create(trial.preview(actor)).expectNext(expected).verifyComplete();
        verifyNoInteractions(client);
        var response = mock(SendSmsResponse.class);
        when(response.getBody()).thenReturn(SendSmsResponseBody.builder().code("OK").build());
        when(client.sendSms(any())).thenReturn(CompletableFuture.completedFuture(response));
        StepVerifier.create(trial.send(actor)).expectNext(expected).verifyComplete();
        StepVerifier.create(trial.send(actor)).expectError(BusinessException.class).verify();
        var sent = ArgumentCaptor.forClass(SendSmsRequest.class);
        verify(client).sendSms(sent.capture());
        assertEquals("13800000001", sent.getValue().getPhoneNumbers());
        assertEquals(expected.templateCode(), sent.getValue().getTemplateCode());
        assertEquals(expected.signName(), sent.getValue().getSignName());
        var variables = new ObjectMapper().readTree(sent.getValue().getTemplateParam());
        assertEquals(1, variables.size());
        assertTrue(variables.path("code").asText().matches("[0-9]{6}"));
        verify(client).close();
    }

    @Test
    void rejectsInvalidAccountsNumbersAndSignaturesBeforeSubmission() {
        user.setDeleted(true);
        StepVerifier.create(trial.send(actor)).expectError(BusinessException.class).verify();
        user.setDeleted(false);
        user.setTelephone("13800000001,13800000002");
        StepVerifier.create(trial.send(actor)).expectError(BusinessException.class).verify();
        user.setTelephone("13800000001");
        configure("其他签名");
        StepVerifier.create(trial.send(actor)).expectError(BusinessException.class).verify();
        verifyNoInteractions(client);
    }

    @Test
    void ownerTrialUsesOnlyGeneratedCodeAndKeepsTheDebtBodyInApp() throws Exception {
        var t = new MessageModels.Template("催费测试", "debt", "{{房号}}欠费{{欠费金额}}元",
                List.of("sms", "app"), SmsTrial.CODE, null, Map.of());
        MessageModels.template(t);
        var store = mock(MessageStore.class);
        var entry = new org.jetlinks.pro.property.base.entity.MessageEntry();
        entry.setStatus("enabled");
        entry.setVersion(1L);
        when(store.get(actor, "template", "t1")).thenReturn(Mono.just(entry));
        when(store.read(entry, MessageModels.Template.class)).thenReturn(t);
        var audience = mock(MessageAudience.class);
        var owner = new MessageModels.Audience("r", "c", "s", "201", "张", "139****0002", null, "73.50", "12月", "水费", "3");
        var target = new MessageAudience.Target(owner, "owner", "13900000002", null);
        when(audience.resolve(actor, "debt", false)).thenReturn(Mono.just(List.of(target)));
        var routes = new MessageChannels.Routes(new AliyunSms(SmsTrial.SIGN, () -> client, new ObjectMapper()), "", Mono.empty());
        when(channels.routes(actor, t.channels())).thenReturn(Mono.just(routes));
        var messages = new PropertyMessages(null, store, audience, channels, null);
        var request = new PropertyMessage("p", "manual:1", "t1", t.channels(), List.of("r"), Map.of(), null);
        StepVerifier.create(messages.prepare(actor, request, false)).assertNext(p -> {
            assertEquals(List.of("短信（139****0002） " + SmsTrial.EXAMPLE, "APP 站内信 201欠费73.50元"), p.preview().examples());
            assertEquals(1, p.smsCount());
            assertEquals(SmsTrial.EXAMPLE, p.rows().get(0).smsContent());
        }).verifyComplete();
        verifyNoInteractions(client);
        var delivery = new org.jetlinks.pro.property.base.entity.MessageDelivery();
        delivery.setChannel("sms");
        delivery.setId("test-delivery");
        var response = mock(SendSmsResponse.class);
        when(response.getBody()).thenReturn(SendSmsResponseBody.builder().code("OK").build());
        when(client.sendSms(any())).thenReturn(CompletableFuture.completedFuture(response));
        var sender = new MessageChannels(store, null, null, null);
        StepVerifier.create(routes.sms().withClient(sender.submit(null, delivery, target, routes, t, target.values(actor, Map.of()))))
                .expectNext("test-delivery").verifyComplete();
        var sent = ArgumentCaptor.forClass(SendSmsRequest.class);
        verify(client).sendSms(sent.capture());
        assertEquals("13900000002", sent.getValue().getPhoneNumbers());
        assertEquals("SMS_332695620", sent.getValue().getTemplateCode());
        var params = new ObjectMapper().readTree(sent.getValue().getTemplateParam());
        assertEquals(1, params.size());
        assertTrue(params.path("code").asText().matches("[0-9]{6}"));
    }

    @Test
    void rejectsAutomatedScheduledAndBulkTrial() {
        var single = new PropertyMessage("p", "manual:1", "t1", List.of("sms"), List.of("r"), Map.of(), null);
        var timed = new PropertyMessage("p", "manual:1", "t1", List.of("sms"), List.of("r"), Map.of(), 9999999999999L);
        var bulk = new PropertyMessage("p", "manual:1", "t1", List.of("sms"), List.of("r","r2"), Map.of(), null);
        assertThrows(BusinessException.class, () -> SmsTrial.validateRequest(single, true));
        assertThrows(BusinessException.class, () -> SmsTrial.validateRequest(timed, false));
        assertThrows(BusinessException.class, () -> SmsTrial.validateRequest(bulk, false));
    }

    @Test
    void cannotMapDebtToVerificationCode() {
        var template = new MessageModels.Template("催费", "debt", "{{欠费金额}}",
                List.of("sms"), "SMS_332695620", null, Map.of("code", "欠费金额"));
        var error = assertThrows(BusinessException.class, () -> MessageModels.template(template));
        assertEquals("error.property_msg_sms_trial_only", error.getMessage());
    }
}
