package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.sdk.service.dysmsapi20170525.AsyncClient;
import com.aliyun.sdk.service.dysmsapi20170525.models.SendSmsRequest;
import com.aliyun.sdk.service.dysmsapi20170525.models.SendSmsResponse;
import com.aliyun.sdk.service.dysmsapi20170525.models.SendSmsResponseBody;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hswebframework.web.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

class AliyunSmsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AsyncClient client = mock(AsyncClient.class);
    private final AliyunSms sms = new AliyunSms("测试物业", () -> client, json);
    private final Template template = new Template("催费", "debt", "{{欠费金额}}",
            List.of("sms"), "SMS_123456789", null, Map.of("amount", "欠费金额"));

    @Test
    void sdkClientCanBeCreatedAndClosedWithoutSending() {
        try (var localClient = AliyunSms.client("testId", "testSecret")) {
            assertNotNull(localClient);
        }
    }

    @Test
    void sendsMappedValuesAndReturnsAliyunReference() throws Exception {
        template(template);
        var response = mock(SendSmsResponse.class);
        when(response.getBody()).thenReturn(SendSmsResponseBody.builder().code("OK").bizId("biz-id").build());
        when(client.sendSms(any())).thenReturn(CompletableFuture.completedFuture(response));
        var values = Map.of("欠费金额", "30.25", "业主姓名", "张");
        StepVerifier.create(sms.withClient(sms.send("delivery", "+8613800000001", template, values)))
                .expectNext("biz-id").verifyComplete();
        var sent = ArgumentCaptor.forClass(SendSmsRequest.class);
        verify(client).sendSms(sent.capture());
        var input = sent.getValue();
        assertEquals("13800000001", input.getPhoneNumbers());
        assertEquals("SMS_123456789", input.getTemplateCode());
        assertEquals("测试物业", input.getSignName());
        assertEquals("delivery", input.getOutId());
        assertEquals(Map.of("amount", "30.25"), json.readValue(input.getTemplateParam(), Map.class));
        verify(client).close();
    }

    @Test
    void rejectionAndUncertainTransportResultStayDistinct() {
        var response = mock(SendSmsResponse.class);
        when(response.getBody()).thenReturn(SendSmsResponseBody.builder().code("isv.SMS_SIGNATURE_ILLEGAL").build());
        when(client.sendSms(any())).thenReturn(CompletableFuture.completedFuture(response))
                .thenReturn(CompletableFuture.failedFuture(new TimeoutException()));
        Mono<String> send = sms.withClient(sms.send("d", "13800000001", template, Map.of("欠费金额", "1")));
        StepVerifier.create(send).expectError(BusinessException.class).verify();
        StepVerifier.create(send).expectError(TimeoutException.class).verify();
        verify(client, times(2)).sendSms(any());
        verify(client, times(2)).close();
    }

    @Test
    void onlyApprovedCodeFormatCanBeConfigured() {
        assertThrows(BusinessException.class, () -> template(new Template("催费", "debt", "hello",
                List.of("sms"), "old-platform-id", null, Map.of())));
    }

    @Test
    void encryptionIsScopedAndRequiresADeploymentKey() {
        var credentials = new SmsCredentials(Base64.getEncoder().encodeToString(new byte[32]));
        var actor = new MessageAccess.Actor("t", "app", "p", "u", "A", "P");
        var other = new MessageAccess.Actor("t", "app", "other", "u", "A", "Other");
        var sealed = credentials.encrypt(actor, "testId", "testSecret");
        assertNotEquals(sealed, credentials.encrypt(actor, "testId", "testSecret"));
        assertEquals("testSecret", credentials.decrypt(actor, "testId", sealed));
        assertThrows(BusinessException.class, () -> credentials.decrypt(other, "testId", sealed));
        assertThrows(BusinessException.class, () -> credentials.decrypt(actor, "otherId", sealed));
        assertThrows(BusinessException.class, () -> new SmsCredentials("").encrypt(actor, "id", "secret"));
    }
}
