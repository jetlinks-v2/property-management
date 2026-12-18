package org.jetlinks.pro.property.warehouse.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.crud.annotation.EnableEasyormRepository;
import org.hswebframework.web.crud.configuration.EasyormConfiguration;
import org.hswebframework.web.crud.configuration.EntityFactoryConfiguration;
import org.hswebframework.web.crud.configuration.R2dbcSqlExecutorConfiguration;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.jetlinks.pro.property.base.user.PropertyEmployeeInfo;
import org.jetlinks.pro.property.warehouse.entity.WarehouseMasterEntity;
import org.jetlinks.pro.property.warehouse.model.WarehouseMasterRequests.Import;
import org.jetlinks.pro.property.warehouse.model.WarehouseMasterRequests.Input;
import org.jetlinks.pro.property.warehouse.model.WarehouseMasterRequests.ImportRow;
import org.jetlinks.pro.property.warehouse.model.WarehouseMasterRequests.ImportIssue;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcAutoConfiguration;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.GenericContainer;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = WarehouseMasterPersistenceTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class WarehouseMasterPersistenceTest {
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final GenericContainer<?> POSTGRES = new GenericContainer<>("postgres:16-alpine")
            .withEnv("POSTGRES_PASSWORD", "test-password")
            .withEnv("POSTGRES_DB", "warehouse_masters_test")
            .withExposedPorts(5432);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://127.0.0.1:" + POSTGRES.getMappedPort(5432)
                + "/warehouse_masters_test");
        registry.add("spring.r2dbc.username", () -> "postgres");
        registry.add("spring.r2dbc.password", () -> "test-password");
        registry.add("easyorm.dialect", () -> "postgres");
        registry.add("easyorm.default-schema", () -> "public");
    }

    @Autowired WarehouseMasterService service;
    @Autowired ReactiveRepository<WarehouseMasterEntity, String> masters;

    @Test
    void projectScopeFiltersQueriesAndPreventsCrossProjectReferences() {
        var category = service.create("CATEGORY", category("scope-a", "项目甲分类", null, null)).block(WAIT);
        assertEquals("scope-a", category.getProjectId());
        assertFailure(service.create("MATERIAL", material("scope-b", category.getId())), 404);
        assertFailure(service.update("CATEGORY", category.getId(), category("scope-b", "跨项目", true, 1)), 404);
        assertTrue(service.query("CATEGORY", "scope-b", category.getCode(), null, 0, 10).block(WAIT).getData().isEmpty());
        StepVerifier.create(service.options("not-visible"))
                .expectError(AccessDenyException.class).verify(WAIT);
        assertEquals(List.of(category.getId()), service.query("CATEGORY", "scope-a", "项目甲", "enabled", 0, 10)
                .block(WAIT).getData().stream().map(WarehouseMasterEntity::getId).toList());
        assertEquals(List.of(category.getId()), service.query("CATEGORY", "scope-a", category.getCode(), "enabled", 0, 10)
                .block(WAIT).getData().stream().map(WarehouseMasterEntity::getId).toList());
    }

    @Test
    void generatedCodesRemainStableAcrossUpdatesAndReferencesProtectWrites() {
        var category = service.create("CATEGORY", category("version-a", "分类", null, null)).block(WAIT);
        var row = service.create("MATERIAL", material("version-a", category.getId())).block(WAIT);
        assertEquals("分类", row.getCategoryName());
        assertFailure(service.delete("CATEGORY", category.getId(), 1), 409);
        assertFailure(service.update("CATEGORY", category.getId(), category("version-a", "新名称", false, 9)), 409);
        var disabled = service.update("CATEGORY", category.getId(), category("version-a", "新名称", false, 1)).block(WAIT);
        assertFalse(disabled.getEnabled());
        assertEquals(2, disabled.getVersion());
        assertEquals(category.getCode(), disabled.getCode());
        assertTrue(category.getCode().startsWith("CAT-"));
        assertFailure(service.require("version-a", "CATEGORY", category.getId()), 409);
        assertEquals(category.getId(), service.requireExisting("version-a", "CATEGORY", category.getId()).block(WAIT).getId());
        service.delete("MATERIAL", row.getId(), 1).block(WAIT);
        service.delete("CATEGORY", category.getId(), 2).block(WAIT);
        assertTrue(masters.findById(category.getId()).block(WAIT).getDeleted());
        var replacement = service.create("CATEGORY", category("version-a", "新分类", null, null)).block(WAIT);
        assertNotEquals(category.getId(), replacement.getId());
        assertNotEquals(category.getCode(), replacement.getCode());
        assertFalse(service.options("version-a").block(WAIT).categories().stream()
                .anyMatch(value -> value.getId().equals(category.getId())));
    }

    @Test
    void importReportsAllInvalidCellsBeforeInsertingAnyRowsAndGeneratesCodes() {
        var valid = supplier(null, "新供应商");
        var invalid = new Input(null, "", true, null, "无效类别", null, "坏号码", null,
                null, null, null, null, null, null, null, null, null);
        var rejected = service.importRows("SUPPLIER", new Import("batch-a", List.of(
                new ImportRow(2, valid), new ImportRow(8, invalid)))).block(WAIT);
        assertEquals(0, rejected.importedCount());
        assertEquals(List.of(new ImportIssue(8, "contact", "required"), new ImportIssue(8, "name", "required"),
                new ImportIssue(8, "supplierCategory", "invalidOption"), new ImportIssue(8, "telephone", "invalidPhone")),
                rejected.issues());
        assertTrue(service.query("SUPPLIER", "batch-a", null, null, 0, 10).block(WAIT).getData().isEmpty());

        var accepted = service.importRows("SUPPLIER", new Import("batch-a", List.of(
                new ImportRow(2, valid), new ImportRow(4, supplier(null, "新供应商"))))).block(WAIT);
        assertEquals(2, accepted.importedCount());
        assertTrue(accepted.issues().isEmpty());
        var rows = service.query("SUPPLIER", "batch-a", null, null, 0, 10).block(WAIT).getData();
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(record -> record.getCode().startsWith("SP-")));
        assertNotEquals(rows.get(0).getCode(), rows.get(1).getCode());

        var foreign = service.create("CATEGORY", category("batch-b", "其他项目分类", true, null)).block(WAIT);
        var own = service.create("CATEGORY", category("batch-a", "本项目分类", true, null)).block(WAIT);
        var invalidMaterials = service.importRows("MATERIAL", new Import("batch-a", List.of(
                new ImportRow(2, material("batch-a", own.getId())),
                new ImportRow(6, material("batch-a", foreign.getId()))))).block(WAIT);
        assertEquals(List.of(new ImportIssue(6, "categoryId", "invalidCategory")), invalidMaterials.issues());
        assertTrue(service.query("MATERIAL", "batch-a", null, null, 0, 10).block(WAIT).getData().isEmpty());

        var imported = service.importRows("MATERIAL", new Import("batch-a", List.of(
                new ImportRow(2, material("batch-a", own.getId()))))).block(WAIT);
        assertEquals(1, imported.importedCount());
        assertTrue(service.query("MATERIAL", "batch-a", null, null, 0, 10).block(WAIT).getData().get(0)
                .getCode().startsWith("WL-"));
    }

    @Test
    void warehousePersistsAuthorizedManagerAndPrintSettings() {
        var templates = Map.of("IN", Map.<String, Object>of("title", "入库单", "paper", "A5", "signatures", "经办人 / 仓管员"));
        StepVerifier.create(service.create("WAREHOUSE", warehouse("unknown", null, null, null, templates)))
                .expectError(AccessDenyException.class).verify(WAIT);
        var saved = service.create("WAREHOUSE", warehouse("employee", "1栋101", new BigDecimal("120.5"), null, templates)).block(WAIT);
        var loaded = service.options("settings-a").block(WAIT).warehouses().get(0);
        assertEquals(saved.getId(), loaded.getId());
        assertEquals("项目员工", loaded.getManagerName());
        assertEquals("1栋101", loaded.getAddress());
        assertEquals(0, new BigDecimal("120.5").compareTo(loaded.getArea()));
        assertEquals(templates, loaded.getTemplates());

        service.update("WAREHOUSE", saved.getId(), warehouse("employee", "2栋102", null, 1, Map.of())).block(WAIT);
        var updated = service.options("settings-a").block(WAIT).warehouses().get(0);
        assertEquals("2栋102", updated.getAddress());
        assertNull(updated.getArea());
        assertTrue(updated.getTemplates().isEmpty());
        service.update("WAREHOUSE", saved.getId(), warehouse("employee", "", null, updated.getVersion(), Map.of())).block(WAIT);
        assertNull(service.options("settings-a").block(WAIT).warehouses().get(0).getAddress());
        assertEquals(2, updated.getVersion());
    }

    @Test
    void supplierColumnFiltersMatchOnlySelectedFieldsAndCombineBeforePaging() {
        service.create("SUPPLIER", supplier("batch-b", "含有023的名称")).block(WAIT);
        var matching = service.create("SUPPLIER", new Input("batch-b", "电话筛选供应商", true,
                null, "清洁用品", "筛选专员", "0310-01234567", null, null, null, null, null, null, null,
                null, null, null)).block(WAIT);
        var result = service.query("SUPPLIER", "batch-b", null, null, 0, 1,
                Map.of("telephone", "0310", "contact", "专员")).block(WAIT);
        assertEquals(List.of(matching.getId()), result.getData().stream().map(WarehouseMasterEntity::getId).toList());
        assertEquals(0, service.query("SUPPLIER", "batch-b", null, null, 0, 1,
                Map.of("telephone", "含有023")).block(WAIT).getTotal());
    }

    private static void assertFailure(Mono<?> result, int status) {
        StepVerifier.create(result).expectErrorMatches(error -> error instanceof BusinessException business
                && business.getStatus() == status).verify(WAIT);
    }

    private static Input category(String project, String name, Boolean enabled, Integer version) {
        return new Input(project, name, enabled, null, null, null, null, null, null,
                null, null, null, null, null, null, version, null);
    }

    private static Input material(String project, String categoryId) {
        return new Input(project, "清洁用品", true, categoryId, null, null, null, null, null,
                null, "500 mL", "瓶", null, null, null, null, null);
    }

    private static Input supplier(String project, String name) {
        return new Input(project, name, true, null, "清洁用品", "联系人", "023-12345678", null,
                null, null, null, null, null, null, null, null, null);
    }

    private static Input warehouse(String manager, String address, BigDecimal area, Integer version, Map<String, Map<String, Object>> templates) {
        return new Input("settings-a", "物资仓库", true, null, null, null, null, address,
                manager, area, null, null, null, null, null, version, templates);
    }

    @SpringBootConfiguration
    @org.springframework.context.annotation.Import({WarehouseMasterService.class, WarehouseDocuments.class,
            WarehouseDocumentRead.class, WarehouseDocumentReferences.class, WarehouseInventory.class,
            StockStatusTerm.class, StockLookupTerm.class, WarehouseSummary.class, DefaultWarehouseIssueService.class})
    @EnableTransactionManagement(proxyTargetClass = true)
    @EnableEasyormRepository("org.jetlinks.pro.property.warehouse.entity")
    @ImportAutoConfiguration({EasyormConfiguration.class, R2dbcSqlExecutorConfiguration.class,
            R2dbcAutoConfiguration.class, R2dbcTransactionManagerAutoConfiguration.class,
            TransactionAutoConfiguration.class, ValidationAutoConfiguration.class, EntityFactoryConfiguration.class})
    static class Config {
        @Bean
        WarehouseAccess access() {
            return new WarehouseAccess() {
                @Override
                public Mono<List<PropertyProjectInfo>> projectOptions() {
                    return Mono.deferContextual(context -> Mono.just(context.<List<String>>getOrDefault("projects",
                            List.of("scope-a", "scope-b", "version-a", "batch-a", "batch-b", "settings-a"))
                            .stream().map(id -> new PropertyProjectInfo(id, id)).toList()));
                }

                @Override
                public Mono<PropertyProjectInfo> project(String projectId) {
                    return projectOptions().flatMapMany(reactor.core.publisher.Flux::fromIterable)
                            .filter(project -> project.id().equals(projectId)).next()
                            .switchIfEmpty(Mono.error(AccessDenyException.NoStackTrace::new));
                }

                @Override
                public Mono<PropertyProjectInfo> writableProject(String projectId) {
                    return Mono.deferContextual(ctx -> Boolean.TRUE.equals(ctx.getOrDefault("readOnly", false))
                            ? Mono.error(new AccessDenyException.NoStackTrace()) : project(projectId));
                }

                @Override
                public Mono<List<org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo>> organizations(
                        String projectId) {
                    return project(projectId).map(project -> {
                        var org = new org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo();
                        org.setId("department");
                        org.setName("项目部门");
                        return List.of(org);
                    });
                }

                @Override
                public Mono<PropertyEmployeeInfo> employee(String projectId, String userId) {
                    return project(projectId).flatMap(project -> "employee".equals(userId)
                            ? Mono.just(new PropertyEmployeeInfo(userId, "项目员工", null, List.of(projectId)))
                            : Mono.error(AccessDenyException.NoStackTrace::new));
                }
            };
        }
    }
}
