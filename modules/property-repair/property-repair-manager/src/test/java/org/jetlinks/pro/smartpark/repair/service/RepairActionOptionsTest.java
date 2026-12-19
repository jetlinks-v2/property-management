package org.jetlinks.pro.smartpark.repair.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveQuery;
import org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class RepairActionOptionsTest {
    private final RepairContext context = new RepairContext("tenant", "application", "staff", "员工");
    private final RepairConfigurationService configurations = mock(RepairConfigurationService.class);
    private final RepairDefaultLevelService defaults = mock(RepairDefaultLevelService.class);
    private final RepairFormOptionsService options = new RepairFormOptionsService(configurations, defaults);
    private final RepairOrderEntity order = new RepairOrderEntity();

    RepairActionOptionsTest() {
        order.setBusinessProjectId("order-project");
        order.setCategoryId("order-category");
    }

    @Test
    void firstFollowUsesTheOrdersProjectAndOnlyTheFollowReply() {
        order.setStatus(7);
        var choices = query();
        var category = query();
        when(configurations.createQuery()).thenReturn(choices, category);
        when(choices.fetch()).thenReturn(Flux.just(choice("urgent", "level", Map.of("coefficient", 3)),
            reply("normal-finish", 1), reply("follow", 5), reply("abnormal-finish", 7)));
        when(category.fetchOne()).thenReturn(Mono.just(choice("order-category", "category",
            Map.of("finishTimeLimitDays", 7, "callbackRoleId", "private-role"))));

        StepVerifier.create(options.actionChoices(context, order, "follow"))
            .assertNext(result -> {
                assertEquals(List.of("urgent", "follow", "order-category"),
                    result.stream().map(RepairFormOptionsService.StaffChoice::id).toList());
                assertEquals(Map.of(), result.get(0).configuration());
                assertEquals(Map.of("content", "follow"), result.get(1).configuration());
                assertEquals(Map.of("finishTimeLimitDays", 7), result.get(2).configuration());
            })
            .verifyComplete();

        verify(choices).where("applicationId", context.applicationId());
        verify(choices).and("tenantId", context.tenantId());
        verify(choices).and("businessProjectId", order.getBusinessProjectId());
        verify(choices).and("enabled", true);
        verify(choices).in("kind", List.of("level", "reply"));
        verify(category).and("id", order.getCategoryId());
        verifyNoInteractions(defaults);
    }

    @Test
    void completionFormsUseTheirOwnReplyNode() {
        order.setStatus(1);
        var choices = query();
        when(configurations.createQuery()).thenReturn(choices);
        when(choices.fetch()).thenReturn(Flux.just(reply("normal-finish", 1), reply("follow", 5),
            reply("abnormal-finish", 7)));

        assertReply("finish", "normal-finish");
        assertReply("quote", "normal-finish");
        assertReply("close", "abnormal-finish");
        assertReply("follow", "follow");
    }

    private void assertReply(String action, String id) {
        StepVerifier.create(options.actionChoices(context, order, action))
            .assertNext(result -> assertEquals(List.of(id),
                result.stream().map(RepairFormOptionsService.StaffChoice::id).toList()))
            .verifyComplete();
    }

    @SuppressWarnings("unchecked")
    private static ReactiveQuery<RepairConfigurationEntity> query() {
        return (ReactiveQuery<RepairConfigurationEntity>) mock(ReactiveQuery.class, RETURNS_SELF);
    }

    private RepairConfigurationEntity reply(String id, int node) {
        return choice(id, "reply", Map.of("staticNode", node, "content", id));
    }

    private RepairConfigurationEntity choice(String id, String kind, Map<String, Object> data) {
        RepairConfigurationEntity row = new RepairConfigurationEntity();
        row.setId(id);
        row.setName(id);
        row.setBusinessProjectId(order.getBusinessProjectId());
        row.setKind(kind);
        row.setEnabled(true);
        row.setConfiguration(data);
        return row;
    }
}
