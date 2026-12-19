package org.jetlinks.pro.property.base.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.hswebframework.web.crud.annotation.EnableEasyormRepository;
import org.hswebframework.web.crud.configuration.EasyormConfiguration;
import org.hswebframework.web.crud.configuration.EntityFactoryConfiguration;
import org.hswebframework.web.crud.configuration.R2dbcSqlExecutorConfiguration;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.io.file.FileManager;
import org.jetlinks.pro.io.file.FileInfo;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.command.register.CommandServiceEndpointRegister;
import org.jetlinks.pro.property.base.command.PropertyOrganizationCommandSupport;
import org.jetlinks.pro.property.base.command.QueryPropertyOrganizationTreeCommand;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.base.entity.PropertyOrganizationEntity;
import org.jetlinks.pro.property.base.organization.OrganizationType;
import org.jetlinks.sdk.server.auth.OrganizationInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcAutoConfiguration;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.GenericContainer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 使用独立 PostgreSQL 容器验证真实事务、CAS 和权限边界，不触碰本机业务数据库。 */
@SpringBootTest(
        classes = OrganizationPersistenceTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class OrganizationPersistenceTest {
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

    @Autowired ReactiveRepository<PropertyOrganizationEntity, String> organizations;

    @Test
    void organizationCommandPreservesCallerAssetScopeAndRejectsAnonymous() {
        organizations.deleteById(organizations.createQuery().fetch().map(PropertyOrganizationEntity::getId)).block(TIMEOUT);
        for (var node : List.of(org("company", null, "不可见公司"), org("park", "company", "可见项目"))) {
            var row = new PropertyOrganizationEntity();
            row.setId(node.getId());
            row.setName(node.getName());
            row.setParentId(node.getParentId());
            row.setDeleted(false);
            row.setVersion(0L);
            organizations.insert(row).block(TIMEOUT);
        }
        StepVerifier.create(organizationTreeCommand().contextWrite(access(Set.of("park"))))
                .assertNext(
                        park -> {
                            assertEquals("park", park.getId());
                            assertEquals("可见项目", park.getName());
                            assertTrue(park.getChildren().isEmpty());
                        })
                .verifyComplete();
        StepVerifier.create(organizationTreeCommand().contextWrite(access(Set.of())))
                .verifyComplete();
        StepVerifier.create(organizationTreeCommand())
                .expectError(
                        org.hswebframework.web.authorization.exception.UnAuthorizedException.class)
                .verify(TIMEOUT);
    }

    @Test
    void organizationCommandRestoresTypedNestedResponse() {
        var command = new QueryPropertyOrganizationTreeCommand();
        var result =
                (PropertyOrganizationInfo)
                        command.createResponseData(
                                Map.of(
                                        "id",
                                        "company",
                                        "name",
                                        "重庆测试公司",
                                        "children",
                                        List.of(
                                                Map.of(
                                                        "id",
                                                        "park",
                                                        "name",
                                                        "5G园区",
                                                        "organizationType",
                                                        "project",
                                                        "children",
                                                        List.of()))));
        assertEquals("company", result.getId());
        assertNull(result.getOrganizationType());
        assertEquals("park", result.getChildren().get(0).getId());
        assertEquals(OrganizationType.project, result.getChildren().get(0).getOrganizationType());
    }

    private Flux<PropertyOrganizationInfo> organizationTreeCommand() {
        return CommandSupportManagerProviders.getCommandSupport(
                        QueryPropertyOrganizationTreeCommand.SERVICE_ID)
                .switchIfEmpty(
                        Mono.error(
                                new IllegalStateException("Organization command not registered")))
                .flatMapMany(
                        support -> support.execute(new QueryPropertyOrganizationTreeCommand()));
    }

    private static OrganizationInfo org(String id, String parent, String name) {
        var node = new OrganizationInfo();
        node.setId(id);
        node.setParentId(parent);
        node.setName(name);
        return node;
    }

    @SuppressWarnings("unchecked")
    private Context access(Set<String> allowed) {
        // 保留真实静态 Holder 解析与服务检查，仅替换外部资产授权结果。
        AssetsHolder holder = mock(AssetsHolder.class);
        when(holder.assertPermission(anyString(), anyCollection(), any()))
                .thenAnswer(
                        call -> {
                            var ids = (java.util.Collection<?>) call.getArgument(1);
                            return allowed.containsAll(ids)
                                    ? Mono.empty()
                                    : Mono.error(new AccessDenyException.NoStackTrace());
                        });
        when(holder.filter(any(Flux.class), any(), any(java.util.function.Function.class), any()))
                .thenAnswer(
                        call ->
                                ((Flux<org.jetlinks.pro.property.base.entity.PlatformOrganization>) call.getArgument(0))
                                        .filter(node -> allowed.contains(node.getId())));
        var user = new SimpleUser();
        user.setId("tester");
        user.setUsername("测试人员");
        var auth = new SimpleAuthentication();
        auth.setUser(user);
        return Context.of(AssetsHolder.class, holder, Authentication.class, auth)
                .putAll(org.jetlinks.pro.tenant.holder.TenantHolder.makeCurrent("tenant-a").readOnly());
    }

    @SpringBootConfiguration
    @Import({ArchiveScope.class, PropertyOrganizationCommandSupport.class, CommandServiceEndpointRegister.class})
    @EnableTransactionManagement(proxyTargetClass = true)
    @EnableEasyormRepository("org.jetlinks.pro.property.base.entity")
    @ImportAutoConfiguration({
        EasyormConfiguration.class,
        R2dbcSqlExecutorConfiguration.class,
        R2dbcAutoConfiguration.class,
        R2dbcTransactionManagerAutoConfiguration.class,
        TransactionAutoConfiguration.class,
        EntityFactoryConfiguration.class
    })
    static class Config {
        @Bean
        FileManager files() {
            return mock(FileManager.class);
        }

        @Bean
        SaasOrganizationSource source(ReactiveRepository<PropertyOrganizationEntity, String> organizations) {
            return new SaasOrganizationSource() {
                @Override
                public Mono<List<OrganizationInfo>> fetchAll() {
                    return organizations.createQuery().where("deleted", false).fetch()
                            .map(row -> org(row.getId(), row.getParentId(), row.getName())).collectList();
                }
            };
        }

        @Bean
        SaasProjectSource projectSource(ReactiveRepository<PropertyOrganizationEntity, String> organizations,
                ReactiveRepository<org.jetlinks.pro.property.base.entity.PropertySpaceBindingEntity, String> bindings) {
            return new SaasProjectSource(null) {
                @Override
                Mono<Set<String>> memberships(Authentication auth) {
                    return organizations.createQuery().where("deleted", false).fetch()
                            .map(PropertyOrganizationEntity::getId).collect(java.util.stream.Collectors.toSet());
                }

                @Override
                public Flux<Link> links(java.util.Collection<String> ids) {
                    if (ids.isEmpty()) return Flux.empty();
                    return bindings.createQuery().in("id", ids).and("deleted", false).fetch()
                            .filter(row -> row.getOrganizationId() != null)
                            .map(row -> new Link(row.getOrganizationId(), row.getId()));
                }
            };
        }

        @Bean
        PropertyOrganizationService service(SaasOrganizationSource source,
                org.springframework.beans.factory.ObjectProvider<org.jetlinks.pro.assets.AssetManager> assets) {
            return new PropertyOrganizationService(source, assets.getIfAvailable(Config::tenantAssets));
        }

        static org.jetlinks.pro.assets.AssetManager tenantAssets() {
            var manager = mock(org.jetlinks.pro.assets.AssetManager.class);
            when(manager.getAssets(any(org.jetlinks.pro.assets.AssetType.class), any(java.util.Collection.class)))
                    .thenAnswer(call -> Flux.fromIterable(call.<java.util.Collection<String>>getArgument(1))
                            .map(id -> new org.jetlinks.pro.assets.DefaultAsset(id, id, call.<org.jetlinks.pro.assets.AssetType>getArgument(0))
                                    .withOption("tenantId", "tenant-a")));
            return manager;
        }
    }
}
