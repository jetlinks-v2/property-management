package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.crud.annotation.EnableEasyormRepository;
import org.hswebframework.web.crud.configuration.EasyormConfiguration;
import org.hswebframework.web.crud.configuration.EntityFactoryConfiguration;
import org.hswebframework.web.crud.configuration.R2dbcSqlExecutorConfiguration;
import org.jetlinks.pro.property.base.entity.MessageDelivery;
import org.jetlinks.pro.property.base.entity.MessageEntry;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcAutoConfiguration;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;

import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.*;

@SpringBootTest(
        classes = MessagePersistenceTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class MessagePersistenceTest {
    static final Duration TIMEOUT = Duration.ofSeconds(15);
    static final GenericContainer<?> POSTGRES =
            new GenericContainer<>("postgres:16-alpine")
                    .withEnv("POSTGRES_PASSWORD", "test-password")
                    .withEnv("POSTGRES_DB", "organization_test")
                    .withExposedPorts(5432);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add(
                "spring.r2dbc.url",
                () ->
                        "r2dbc:postgresql://127.0.0.1:"
                                + POSTGRES.getMappedPort(5432)
                                + "/organization_test");
        registry.add("spring.r2dbc.username", () -> "postgres");
        registry.add("spring.r2dbc.password", () -> "test-password");
        registry.add("easyorm.dialect", () -> "postgres");
        registry.add("easyorm.default-schema", () -> "public");
    }

    @SpringBootConfiguration
    @EnableEasyormRepository("org.jetlinks.pro.property.base.entity")
    @ImportAutoConfiguration({
        EasyormConfiguration.class,
        R2dbcSqlExecutorConfiguration.class,
        R2dbcAutoConfiguration.class,
        R2dbcTransactionManagerAutoConfiguration.class,
        TransactionAutoConfiguration.class,
        EntityFactoryConfiguration.class
    })
    static class Config {}

    @Autowired ReactiveRepository<MessageEntry, String> rows;
    @Autowired ReactiveRepository<MessageDelivery, String> deliveries;

    @Test
    void projectSmsCredentialsRemainPrivateAndCanBeReusedOnEdit() throws Exception {
        var json = new ObjectMapper();
        var store = new MessageStore(rows, deliveries, json);
        var actor = new MessageAccess.Actor("T", "app", "sms-project", "sender", "sender", "园区");
        var scope = mock(ArchiveScope.class);
        when(scope.lock(actor.project())).thenReturn(Mono.empty());
        var credentials = new SmsCredentials(Base64.getEncoder().encodeToString(new byte[32]));
        var settings = new MessageSettings(store, credentials, scope, null, null);
        var data = json.createObjectNode().put("type", "sms").put("name", "短信").put("company", "物业")
                .put("accessKeyId", "testId").put("signName", "测试签名");
        assertThrows(org.hswebframework.web.exception.BusinessException.class, () ->
                settings.save(actor, "account", new Edit(null, null, true, data)).block(TIMEOUT));
        data.put("accessKeySecret", "private-test-value");
        var entry = settings.save(actor, "account", new Edit(null, null, true, data)).block(TIMEOUT);
        assertFalse(entry.getPayload().contains("private-test-value"));
        assertFalse(json.writeValueAsString(entry).contains("encryptedSecret"));
        var view = settings.list(actor, "account").single().block(TIMEOUT);
        String response = json.writeValueAsString(view);
        assertFalse(response.contains("private-test-value"));
        assertFalse(response.contains("encryptedSecret"));
        assertTrue(response.contains("测试签名"));
        data.remove("accessKeySecret");
        data.put("encryptedSecret", "injected").put("signName", "新签名");
        var edited = settings.save(actor, "account", new Edit(entry.getId(), 0L, true, data)).block(TIMEOUT);
        var encrypted = json.readTree(edited.getPayload()).get("encryptedSecret").asText();
        assertEquals("private-test-value", credentials.decrypt(actor, "testId", encrypted));
        var routes = new MessageChannels(store, null, credentials).routes(actor, List.of("sms")).block(TIMEOUT);
        assertNotNull(routes.sms());
        data.put("accessKeyId", "newId");
        assertThrows(org.hswebframework.web.exception.BusinessException.class, () ->
                settings.save(actor, "account", new Edit(entry.getId(), 1L, true, data)).block(TIMEOUT));
        data.put("accessKeySecret", "new-private-value");
        var changed = settings.save(actor, "account", new Edit(entry.getId(), 1L, false, data)).block(TIMEOUT);
        assertEquals("new-private-value", credentials.decrypt(actor, "newId",
                json.readTree(changed.getPayload()).get("encryptedSecret").asText()));
        assertThrows(org.hswebframework.web.exception.BusinessException.class, () ->
                store.account(actor, "sms").block(TIMEOUT));
    }

    @Test
    void scopeIdempotencyAndSingleClaim() {
        var store = new MessageStore(rows, deliveries, new ObjectMapper());
        var actor = new MessageAccess.Actor("T", "app", "p", "sender", "sender", "园区");
        var a = mock(MessageAccess.class);
        when(a.require("p", "property-message", "send")).thenReturn(Mono.just(actor));
        var scope = mock(ArchiveScope.class);
        when(scope.lock("p")).thenReturn(Mono.empty());
        var audience = mock(MessageAudience.class);
        var home = new Audience("r", "c", "s", "101", "张", "***", null, "", "", "", "0");
        when(audience.resolve(actor, "activity", false))
                .thenReturn(Mono.just(List.of(new MessageAudience.Target(home, "u", "", null))));
        var service =
                new PropertyMessages(a, store, audience, new MessageChannels(store, null, null), scope);
        var template =
                new Template("测试", "activity", "您好{{业主姓名}}", List.of("app"), null, null, null);
        var r = store.create(actor, "template", template.name(), template);
        rows.insert(r).block(TIMEOUT);
        assertTrue(
                store.list(
                                new MessageAccess.Actor("T", "app", "q", "sender", "sender", "园区"),
                                "template")
                        .collectList()
                        .block(TIMEOUT)
                        .isEmpty());
        var body =
                new PropertyMessage(
                        "p", "invoice-1", r.getId(), List.of("app"), List.of("r"), Map.of(), null);
        var first = service.enqueue(body, false).block(TIMEOUT);
        assertEquals(first, service.enqueue(body, false).block(TIMEOUT));
        assertEquals(1, store.list(actor, "batch").count().block(TIMEOUT));
        var claim = store.get(actor, "batch", first.batchId()).block(TIMEOUT);
        var stale = store.get(actor, "batch", first.batchId()).block(TIMEOUT);
        claim.setStatus("running");
        store.update(claim).block(TIMEOUT);
        assertThrows(
                org.hswebframework.web.exception.BusinessException.class,
                () -> store.update(stale).block(TIMEOUT));
        assertThrows(
                org.hswebframework.web.exception.BusinessException.class,
                () ->
                        service.enqueue(
                                        new PropertyMessage(
                                                "p",
                                                "invoice-2",
                                                r.getId(),
                                                List.of("app"),
                                                List.of("other"),
                                                Map.of(),
                                                null),
                                        false)
                                .block(TIMEOUT));
        assertEquals(1, store.list(actor, "batch").count().block(TIMEOUT));

        var channel = mock(MessageChannels.class);
        when(channel.submit(any(), any(), any(), any(), any()))
                .thenReturn(Mono.just("example-call-id"));
        when(a.resume(any(), any()))
                .thenAnswer(
                        call -> {
                            java.util.function.Supplier<Mono<Void>> action = call.getArgument(1);
                            return Mono.defer(action);
                        });
        var worker = new MessageWorker(a, store, service, channel);
        var req =
                new PropertyMessage(
                        "p", "invoice-3", r.getId(), List.of("app"), List.of("r"), Map.of(), null);
        var next = service.enqueue(req, false).block(TIMEOUT);
        worker.poll().block(TIMEOUT);
        worker.poll().block(TIMEOUT);
        verify(channel, times(1)).submit(any(), any(), any(), any(), any());
        assertEquals(
                "submitted", store.get(actor, "batch", next.batchId()).block(TIMEOUT).getStatus());
        var d = deliveries.createQuery().where("batchId", next.batchId()).fetchOne().block(TIMEOUT);
        assertEquals("您好张", d.getContent());
        assertEquals("example-call-id", d.getReference());
        assertEquals("submitted", d.getStatus());
    }
}
