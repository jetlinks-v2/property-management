package org.jetlinks.pro.smartpark.repair.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveQuery;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.base.user.PropertyUserInfo;
import org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepairStaffIntakeOptionsTest {
    private final RepairContext context = new RepairContext("tenant", "application", "staff", "员工");
    private final RepairContextProvider contexts = mock(RepairContextProvider.class);
    private final RepairDirectory directory = spy(new RepairDirectory(null, null));
    private final RepairDefaultLevelService defaultLevels = mock(RepairDefaultLevelService.class);
    private final RepairConfigurationService configurations = mock(RepairConfigurationService.class);
    private final PropertyOrganizationInfo project = new PropertyOrganizationInfo();

    RepairStaffIntakeOptionsTest() {
        project.setId("allowed-project");
        doReturn(Flux.just(project)).when(directory).projects();
        doReturn(Mono.just(new PropertyUserInfo())).when(directory).employee(context.userId());
        when(contexts.current()).thenReturn(Mono.just(context));
    }

    @Test
    @SuppressWarnings("unchecked")
    void staffCanUseChoicesCreatedBySomeoneElseWithinTheAuthorizedProject() {
        var category = new RepairConfigurationEntity();
        category.setId("category-id");
        category.setBusinessProjectId(project.getId());
        category.setCreatorId("configuration-admin");
        category.setKind("category");
        category.setName("门禁");
        category.setEnabled(true);
        category.setConfiguration(Map.of("deviceEnabled", true, "processRoleId", "internal-role"));

        var query = (ReactiveQuery<RepairConfigurationEntity>) mock(ReactiveQuery.class, RETURNS_SELF);
        when(configurations.createQuery()).thenReturn(query);
        when(query.fetch()).thenReturn(Flux.just(category));
        when(defaultLevels.ensure(context, project)).thenReturn(Mono.empty());

        StepVerifier.create(manager().staffIntakeOptions(project.getId()))
            .assertNext(choices -> {
                assertEquals(1, choices.size());
                assertEquals(category.getId(), choices.get(0).id());
                assertEquals(category.getName(), choices.get(0).name());
                assertEquals(Map.of("deviceEnabled", true), choices.get(0).configuration());
            })
            .verifyComplete();

        verify(query).where("applicationId", context.applicationId());
        verify(query).and("tenantId", context.tenantId());
        verify(query).and("businessProjectId", project.getId());
        verify(query).and("enabled", true);
        verify(query).in("kind", List.of("category", "channel", "label", "description", "level", "intakeOptions"));
    }

    @Test
    void staffCannotReadOrInitializeChoicesOutsideTheAuthorizedDirectory() {
        StepVerifier.create(manager().staffIntakeOptions("other-project"))
            .expectErrorMessage("error.repair.project_not_enabled")
            .verify();
        verifyNoInteractions(configurations, defaultLevels);
    }

    private RepairOrderManager manager() {
        return new RepairOrderManager(contexts, null, null, null, directory, directory, directory,
            null, null, null, null, null, null, null, null, null, null, null,
            new RepairFormOptionsService(configurations, defaultLevels));
    }
}
