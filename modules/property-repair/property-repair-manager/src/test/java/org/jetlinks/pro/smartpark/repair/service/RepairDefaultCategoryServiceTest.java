package org.jetlinks.pro.smartpark.repair.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.smartpark.repair.entity.RepairCategoryInitializationEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepairDefaultCategoryServiceTest {
    private final RepairContext context = new RepairContext("tenant", "app", "user", "管理员");

    @Test
    void copiesPrototypeTreeIntoProjectWithRealParentIdsAndEndToEndSortOrder() {
        var rows = RepairDefaultCategoryService.buildCategories(context, "project", 42L);
        assertEquals(249, rows.size());
        assertEquals(List.of("工程", "保洁", "秩序", "客服", "绿化", "设施设备", "投诉"), rows.stream()
            .filter(row -> row.getParentId() == null).map(RepairConfigurationEntity::getName).toList());
        var byId = rows.stream().collect(Collectors.toMap(RepairConfigurationEntity::getId, row -> row));
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            assertEquals(i + 1, row.getSortIndex());
            assertEquals("app", row.getApplicationId());
            assertEquals("project", row.getBusinessProjectId());
            assertEquals("tenant", row.getExtension("tenantId"));
            assertEquals("管理员", row.getCreatorName());
            assertEquals(42L, row.getModifyTime());
            assertEquals(Boolean.TRUE, row.getEnabled());
            assertEquals(Boolean.FALSE, row.getConfiguration().get("flowConfigured"));
            if (row.getParentId() != null) assertTrue(byId.get(row.getParentId()).getSortIndex() < row.getSortIndex());
        }
        var tree = rows.stream().filter(row -> row.getName().equals("乔木枯萎")).findFirst().orElseThrow();
        assertEquals(221, tree.getSortIndex());
        var parent = byId.get(tree.getParentId());
        assertEquals("绿植养护问题", parent.getName());
        assertEquals("绿化", byId.get(parent.getParentId()).getName());

        var other = RepairDefaultCategoryService.buildCategories(context, "other-project", 42L);
        assertTrue(other.stream().noneMatch(row -> byId.containsKey(row.getId())));
    }

    @SuppressWarnings("unchecked")
    @Test
    void checksProjectPermissionAndHonorsTheReceiptEvenAfterAllCategoriesWereRemoved() {
        var contexts = mock(RepairContextProvider.class);
        when(contexts.current()).thenReturn(Mono.just(context));
        var directory = mock(RepairDirectory.class);
        when(directory.project("denied")).thenReturn(Mono.error(new IllegalStateException("project denied")));
        when(directory.project("allowed")).thenReturn(Mono.just(new PropertyOrganizationInfo()));
        var configurations = mock(RepairConfigurationService.class);
        var receipts = (ReactiveRepository<RepairCategoryInitializationEntity, String>) mock(ReactiveRepository.class);
        when(receipts.findById(anyString())).thenReturn(Mono.just(new RepairCategoryInitializationEntity()));
        var service = new RepairDefaultCategoryService(contexts, directory, configurations, receipts);

        StepVerifier.create(service.initialize("denied")).expectErrorMessage("project denied").verify();
        verifyNoInteractions(receipts, configurations);

        StepVerifier.create(service.initialize("allowed")).expectNext(0).verifyComplete();
        verify(receipts).findById(anyString());
        verifyNoInteractions(configurations);
    }
}
