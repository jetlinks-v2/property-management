package org.jetlinks.pro.smartpark.repair.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveQuery;
import org.hswebframework.ezorm.rdb.executor.SqlRequest;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.ezorm.rdb.mapping.ReactiveUpdate;
import org.hswebframework.ezorm.rdb.operator.DatabaseOperator;
import org.jetlinks.pro.assets.AssetBindManager;
import org.jetlinks.pro.assets.AssetBindRequest;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.smartpark.repair.asset.RepairAssetType;
import org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairLevelInitializationEntity;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepairDefaultLevelServiceTest {
    @Test
    @SuppressWarnings("unchecked")
    void independentProjectsReceiveThreePersistedLevelsOnlyOnce() {
        var configurations = mock(RepairConfigurationService.class);
        var query = mock(ReactiveQuery.class, RETURNS_SELF);
        doReturn(query).when(configurations).createQuery();
        when(query.fetch()).thenReturn(Flux.empty());
        var receipts = (ReactiveRepository<RepairLevelInitializationEntity, String>) mock(ReactiveRepository.class);
        var receivedIds = new java.util.HashSet<String>();
        var lastProject = new AtomicReference<String>();
        when(receipts.findById(anyString())).thenAnswer(call -> {
            String id = call.getArgument(0);
            lastProject.set(id);
            return receivedIds.contains(id) ? Mono.just(new RepairLevelInitializationEntity()) : Mono.empty();
        });
        var database = mock(DatabaseOperator.class, RETURNS_DEEP_STUBS);
        when(database.sql().reactive().update(any(SqlRequest.class)))
            .thenReturn(Mono.fromSupplier(() -> receivedIds.add(lastProject.get()) ? 1 : 0));
        var rows = new ArrayList<RepairConfigurationEntity>();
        when(configurations.insertBatch(any(Mono.class))).thenAnswer(call -> {
            Mono<List<RepairConfigurationEntity>> batch = call.getArgument(0);
            return batch.map(inserted -> { rows.addAll(inserted); return inserted.size(); });
        });
        var bindings = mock(AssetBindManager.class);
        var bindingRequests = new ArrayList<AssetBindRequest>();
        when(bindings.bindAssets(any(Publisher.class))).thenAnswer(call ->
            Flux.from((Publisher<AssetBindRequest>) call.getArgument(0)).doOnNext(bindingRequests::add).then());
        var service = new RepairDefaultLevelService(configurations, receipts, database, bindings);
        var context = new RepairContext("tenant", "app", "reader", "员工");
        var first = project("first");
        var second = project("second");

        StepVerifier.create(service.ensure(context, first)).verifyComplete();
        StepVerifier.create(service.ensure(context, second)).verifyComplete();
        rows.remove(0); // 模拟用户移除内置等级，重复读取不恢复。
        StepVerifier.create(service.ensure(context, first)).verifyComplete();
        assertEquals(5, rows.size());
        var secondLevels = rows.stream().filter(row -> "second".equals(row.getBusinessProjectId())).toList();
        assertEquals(List.of("一般", "紧急", "非常紧急"), secondLevels.stream().map(RepairConfigurationEntity::getName).toList());
        assertEquals(List.of(1, 2, 3), secondLevels.stream().map(RepairConfigurationEntity::getSortIndex).toList());
        assertTrue(secondLevels.stream().allMatch(row -> Boolean.TRUE.equals(row.getEnabled()) && "tenant".equals(row.getExtension("tenantId"))));
        assertEquals(Set.of("tenant", "app", "org-first", "org-second"),
            bindingRequests.stream().map(AssetBindRequest::getTargetId).collect(java.util.stream.Collectors.toSet()));
        verify(configurations, times(2)).insertBatch(any(Mono.class));
    }

    @Test
    void existingNamedLevelKeepsIdentityAndCustomLevelsRemainInOrder() {
        var urgent = level("urgent", "紧急", 8);
        urgent.setEnabled(false);
        var older = level("older", "加急", 1);
        var later = level("later", "最紧急", 9);
        assertEquals(Map.of("urgent", 2, "older", 4, "later", 9),
            RepairDefaultLevelService.initialRanks(List.of(older, urgent, later)));
        assertFalse(urgent.getEnabled());
    }

    @Test
    void occupiedRankShiftsAdjacentLevelsForInsertAndMovesInBothDirections() {
        var normal = level("normal", "一般", 1);
        var urgent = level("urgent", "紧急", 2);
        var critical = level("critical", "非常紧急", 3);
        var highest = level("highest", "特急", 5);
        var levels = List.of(normal, urgent, critical, highest);

        assertEquals(Map.of(urgent, 3, critical, 4), RepairDefaultLevelService.shiftedRanks(levels, null, 2));
        assertEquals(Map.of(urgent, 3), RepairDefaultLevelService.shiftedRanks(levels, critical, 2));
        assertEquals(Map.of(critical, 2, urgent, 1), RepairDefaultLevelService.shiftedRanks(levels, normal, 3));
        assertTrue(RepairDefaultLevelService.shiftedRanks(levels, normal, 4).isEmpty());
        assertTrue(RepairDefaultLevelService.shiftedRanks(levels, normal, 1).isEmpty());
        assertThrows(org.hswebframework.web.exception.BusinessException.class,
            () -> RepairDefaultLevelService.shiftedRanks(levels, null, 0));
        assertThrows(org.hswebframework.web.exception.BusinessException.class,
            () -> RepairDefaultLevelService.shiftedRanks(
                List.of(level("last", "最高", Integer.MAX_VALUE)), null, Integer.MAX_VALUE));
    }

    @Test
    @SuppressWarnings("unchecked")
    void insertingAtOccupiedRankRequiresSavePermissionForEveryShiftedLevel() {
        var configurations = mock(RepairConfigurationService.class);
        var query = mock(ReactiveQuery.class, RETURNS_SELF);
        doReturn(query).when(configurations).createQuery();
        var urgent = level("urgent", "紧急", 2);
        var critical = level("critical", "非常紧急", 3);
        when(query.fetch()).thenReturn(Flux.just(urgent, critical));
        var service = new RepairDefaultLevelService(configurations, null, null, null);
        var context = new RepairContext("tenant", "app", "editor", "员工");
        var input = level(null, "加急", 2);
        input.setBusinessProjectId("second");
        var holder = mock(AssetsHolder.class);
        var ids = List.of("urgent", "critical");
        var denied = new org.hswebframework.web.exception.BusinessException("missing save permission", 403);
        when(holder.assertPermission0(eq(RepairAssetType.repairConfiguration), argThat(actual -> Set.copyOf(actual).equals(Set.copyOf(ids))),
            eq(CrudAssetPermission.save))).thenReturn(Mono.error(denied), Mono.empty());

        StepVerifier.create(service.prepareNewLevel(input, context).contextWrite(c -> c.put(AssetsHolder.class, holder)))
            .expectErrorMatches(error -> error == denied).verify();
        verify(configurations, never()).createUpdate();

        ReactiveUpdate<RepairConfigurationEntity> update = mock(ReactiveUpdate.class, RETURNS_SELF);
        doReturn(update).when(configurations).createUpdate();
        when(update.execute()).thenReturn(Mono.just(1));
        StepVerifier.create(service.prepareNewLevel(input, context).contextWrite(c -> c.put(AssetsHolder.class, holder)))
            .verifyComplete();
        assertEquals(2, input.getSortIndex());
        verify(query, times(2)).and("businessProjectId", "second");
        verify(update).where("id", "urgent");
        verify(update).where("id", "critical");
        verify(update, times(2)).execute();

        input.setSortIndex(null);
        StepVerifier.create(service.prepareNewLevel(input, context)).verifyComplete();
        assertEquals(4, input.getSortIndex());
    }

    private PropertyOrganizationInfo project(String id) {
        var project = new PropertyOrganizationInfo();
        project.setId(id);
        project.setOrganizationId("org-" + id);
        return project;
    }

    private RepairConfigurationEntity level(String id, String name, int rank) {
        var row = new RepairConfigurationEntity();
        row.setId(id);
        row.setName(name);
        row.setSortIndex(rank);
        row.setExtension("tenantId", "tenant");
        return row;
    }
}
