package org.jetlinks.pro.property;

import io.r2dbc.spi.ConnectionFactory;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleDimension;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.jetlinks.pro.assets.AssetBindManager;
import org.jetlinks.pro.assets.AssetManager;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.assets.impl.DynamicCustomDimensionAssetsHolder;
import org.jetlinks.pro.assets.impl.supports.OrgIncludeChildrenAssetsAccessSupport;
import org.jetlinks.pro.assets.impl.supports.OrgIncludeParentAssetsAccessSupport;
import org.jetlinks.pro.authorize.OrgDimensionType;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.property.base.command.QueryPropertyUsersCommand;
import org.jetlinks.pro.property.base.command.QueryPropertyDictionaryOptionsCommand;
import org.jetlinks.pro.property.finance.command.QueryMeterStandardsCommand;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import reactor.core.publisher.Flux;
import reactor.util.context.Context;

import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** 真实统一上下文及隔离 PostgreSQL/Redis；不访问本机业务库或 SaaS，也不替换业务 Bean。 */
@SpringBootTest(classes = PropertyManagementApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class PropertyManagementStartupTest {
    private static final GenericContainer<?> POSTGRES = new GenericContainer<>("postgres:16-alpine")
            .withEnv("POSTGRES_PASSWORD", UUID.randomUUID().toString())
            .withEnv("POSTGRES_DB", "property_unified").withExposedPorts(5432);
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry registry) throws Exception {
        POSTGRES.start();
        REDIS.start();
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://" + POSTGRES.getHost() + ":"
                + POSTGRES.getMappedPort(5432) + "/property_unified");
        registry.add("spring.r2dbc.username", () -> "postgres");
        registry.add("spring.r2dbc.password", () -> POSTGRES.getEnvMap().get("POSTGRES_PASSWORD"));
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("spring.data.redis.database", () -> 0);
        registry.add("easyorm.default-schema", () -> "public");
        registry.add("jetlinks.cluster.port", () -> 0);
        registry.add("jetlinks.cluster.rpc-port", () -> 0);
        registry.add("jetlinks.cluster.seeds", () -> "127.0.0.1:9");
        var token = "isolated-" + UUID.randomUUID();
        registry.add("jetlinks.cluster.rpc-token", () -> token);
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var key = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getEncoder().encodeToString(generator.generateKeyPair().getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";
        registry.add("jetlinks.microservice.token.jwt.decode-key", () -> key);
    }

    @Autowired ApplicationContext context;
    @Autowired DatabaseClient database;
    @Autowired WebTestClient web;
    @Autowired AssetManager assetManager;
    @Autowired AssetBindManager assetBindings;

    @Test
    void modulesUseOneDatabaseAndPublishTheirOriginalProtectedApis() {
        assertEquals(1, context.getBeansOfType(ConnectionFactory.class).size());
        assertEquals(1, context.getBeansOfType(OrgIncludeParentAssetsAccessSupport.class).size());
        assertEquals(1, context.getBeansOfType(OrgIncludeChildrenAssetsAccessSupport.class).size());
        var tables = database.sql("select table_name from information_schema.tables where table_schema='public'")
                .map((row, metadata) -> row.get("table_name", String.class)).all().collectList()
                .block(Duration.ofSeconds(20));
        assertNotNull(tables);
        for (var table : List.of("pm_oa_entry", "pm_organization", "pm_fin_house_setting", "pm_fin_standard", "fe_standard",
                "sp_repair_order", "fe_device", "pm_wh_stock")) {
            assertTrue(tables.contains(table), table);
        }
        web.get().uri("/property/oa").exchange().expectStatus().isUnauthorized();
        web.get().uri("/property/organization/_tree").exchange().expectStatus().isUnauthorized();
        for (var table : List.of("pd_application", "pt_task", "pq_task", "sp_handover_problem")) {
            assertFalse(tables.contains(table), table);
        }
        web.get().uri("/property/warehouse/projects").exchange().expectStatus().isUnauthorized();
        for (var path : List.of("/property/finance/subjects/_query?organizationId=test-org", "/property/facility-energy/tasks/_query",
                "/repair/orders/_query")) {
            web.post().uri(path).bodyValue(java.util.Map.of()).exchange().expectStatus().isUnauthorized();
        }
    }

    @Test
    void baseAndFinanceCommandsRemainDiscoverableInsideTheUnifiedProcess() {
        for (var service : List.of(QueryPropertyUsersCommand.SERVICE_ID,
                QueryPropertyDictionaryOptionsCommand.SERVICE_ID, QueryMeterStandardsCommand.SERVICE_ID)) {
            assertNotNull(CommandSupportManagerProviders.getCommandSupport(service)
                    .block(Duration.ofSeconds(10)), service);
        }
    }

    @Test
    void unifiedSpacePermissionUsesPersistedOrganizationBindings() {
        database.sql("""
                insert into s_dimension_assets_bind
                    (id, target_type, target_id, target_key, asset_type, asset_id, relation, permission, update_time)
                values
                    ('ownership-room-a', 'org', 'ownership-project-a', md5('org|ownership-project-a'), 'space', 'ownership-room-a', 'owner', :owner, 0),
                    ('ownership-room-b', 'org', 'ownership-project-b', md5('org|ownership-project-b'), 'space', 'ownership-room-b', 'owner', :owner, 0),
                    ('ownership-read-only', 'org', 'ownership-project-a', md5('org|ownership-project-a'), 'space', 'ownership-read-only', 'share', :read, 0)
                """)
                .bind("owner", CrudAssetPermission.all_mask)
                .bind("read", CrudAssetPermission.read.getMask())
                .fetch().rowsUpdated().block(Duration.ofSeconds(5));

        var user = new SimpleUser();
        user.setId("ownership-employee");
        var organization = SimpleDimension.of("ownership-project-a", "甲", OrgDimensionType.org, Map.of());
        var authentication = new SimpleAuthentication();
        authentication.setUser(user);
        authentication.setDimensions(List.of(organization));
        authentication.setPermissions(List.of());
        var holder = new DynamicCustomDimensionAssetsHolder(
                assetManager, assetBindings, "space", type -> Flux.just(organization));
        var context = Context.of(Authentication.class, authentication, AssetsHolder.class, holder);
        var spaces = Flux.just("ownership-room-a", "ownership-room-b", "ownership-read-only");
        var spaceType = AssetType.of("space");

        assertEquals(Set.of("ownership-room-a", "ownership-read-only"),
                AssetsHolder.filterAssets(spaces, spaceType, id -> id, CrudAssetPermission.read)
                        .collect(Collectors.toSet()).contextWrite(context).block(Duration.ofSeconds(5)));
        assertEquals(Set.of("ownership-room-a"),
                AssetsHolder.filterAssets(spaces, spaceType, id -> id, CrudAssetPermission.save)
                        .collect(Collectors.toSet()).contextWrite(context).block(Duration.ofSeconds(5)));
    }
}
