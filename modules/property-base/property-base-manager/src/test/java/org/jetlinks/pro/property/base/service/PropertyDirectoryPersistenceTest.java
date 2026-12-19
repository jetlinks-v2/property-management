package org.jetlinks.pro.property.base.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.jetlinks.pro.assets.*;
import org.jetlinks.pro.assets.impl.CreatorAssetsHolder;
import org.jetlinks.pro.assets.scope.AssetScope;
import org.jetlinks.pro.assets.scope.AssetScopeActivation;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.jetlinks.pro.assets.scope.AssetScopeConstraint;
import org.jetlinks.pro.assets.scope.AssetScopeMaterialization;
import org.jetlinks.pro.assets.scope.AssetScopeMaterializer;
import org.jetlinks.pro.assets.scope.AssetScopeMaterializers;
import org.jetlinks.pro.assets.scope.AssetScopeStrategy;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.property.base.command.*;
import org.jetlinks.pro.property.base.entity.*;
import org.jetlinks.pro.property.base.organization.OrganizationType;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.base.user.UserOrganizationTerm;
import org.jetlinks.pro.property.base.web.PropertySpaceController;
import org.jetlinks.pro.property.base.web.PropertySpaceController.DirectoryOption;
import org.jetlinks.pro.tenant.holder.TenantHolder;
import org.jetlinks.pro.tenant.assets.TenantAssetsHolder;
import org.junit.jupiter.api.BeforeEach;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 真实 PostgreSQL 与命令注册，真实创建者/租户 Holder；只替换外部 Cloud 资产读取。 */
@SpringBootTest(classes = PropertyDirectoryPersistenceTest.Config.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PropertyDirectoryPersistenceTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        OrganizationPersistenceTest.database(registry);
    }

    @Autowired ReactiveRepository<PropertyOrganizationEntity, String> organizations;
    @Autowired AssetManager assets;
    @Autowired ReactiveRepository<PropertySpaceEntity, String> spaces;
    @Autowired ReactiveRepository<PropertySpaceBindingEntity, String> bindings;
    @Autowired SaasPersonSource persons;
    @Autowired ReactiveRepository<PropertyUserEntity, String> users;
    @Autowired ReactiveRepository<PropertyUserOrganizationEntity, String> memberships;
    @Autowired ArchiveScope scope;
    @Autowired PropertyUserScope userScope;
    @Autowired PropertyUserService userService;
    @Autowired DatabaseClient database;
    @Autowired PropertyDirectoryCommandSupport directory;
    private final Map<String, Asset> cloudAssets = new HashMap<>();

    @BeforeEach
    void prepare() {
        memberships.deleteById(memberships.createQuery().fetch().map(PropertyUserOrganizationEntity::getId))
            .block(OrganizationPersistenceTest.TIMEOUT);
        organizations.deleteById(organizations.createQuery().fetch().map(PropertyOrganizationEntity::getId))
            .block(OrganizationPersistenceTest.TIMEOUT);
        users.deleteById(users.createQuery().fetch().map(PropertyUserEntity::getId))
            .block(OrganizationPersistenceTest.TIMEOUT);
        bindings.deleteById(bindings.createQuery().fetch().map(PropertySpaceBindingEntity::getId))
            .block(OrganizationPersistenceTest.TIMEOUT);
        spaces.deleteById(spaces.createQuery().fetch().map(PropertySpaceEntity::getId))
            .block(OrganizationPersistenceTest.TIMEOUT);
        cloudAssets.clear();
        reset(assets);
        when(assets.getAssets(any(AssetType.class), anyCollection())).thenAnswer(call -> {
            assertTrue(Set.of("organization", "user", "space").contains(call.<AssetType>getArgument(0).getId()));
            Collection<?> ids = call.getArgument(1);
            return Flux.fromIterable(ids).map(Object::toString).filter(cloudAssets::containsKey).map(cloudAssets::get);
        });
    }

    @Test
    void projectReadCoversOnlyItsOwnSpacesAndDoesNotGrantWrites() {
        add("park", "reader", "tenant-a", null, false);
        add("other", "other", "tenant-a", null, false);
        var snapshot = SpaceSnapshot.from(List.of(
                SpaceSnapshotTest.node("root-park", null, "小区"),
                SpaceSnapshotTest.node("tower", "root-park", "楼栋"),
                SpaceSnapshotTest.node("room", "tower", "101"),
                SpaceSnapshotTest.node("parking", "root-park", "车场"),
                SpaceSnapshotTest.node("removed", "tower", "已删除"),
                SpaceSnapshotTest.node("root-other", null, "其他小区"),
                SpaceSnapshotTest.node("foreign", "root-other", "其他房间")));
        snapshot.get("removed").setDeleted(true);
        for (var id : List.of("tower", "room", "parking", "removed", "foreign")) {
            spaces.insert(snapshot.get(id)).block(OrganizationPersistenceTest.TIMEOUT);
            cloudAssets.put(id, new DefaultAsset(id, id, ArchiveScope.SPACE)
                    .withOption("creatorId", "other").withOption("tenantId", "tenant-a"));
        }
        var service = new PropertySpaceService(scope, spaces, null);
        for (var tree : List.of(service.tree("root-park"), service.archiveTree())) {
            StepVerifier.create(tree.contextWrite(tenantAccess())).assertNext(roots -> {
                assertEquals(1, roots.size());
                var root = roots.get(0);
                assertEquals("root-park", root.getId());
                assertEquals(Set.of("parking", "tower"), root.getChildren().stream()
                        .map(child -> child.getId()).collect(java.util.stream.Collectors.toSet()));
                var tower = root.getChildren().stream().filter(child -> "tower".equals(child.getId()))
                        .findFirst().orElseThrow();
                assertEquals(List.of("room"), tower.getChildren().stream().map(child -> child.getId()).toList());
            }).verifyComplete();
        }
        StepVerifier.create(scope.spaces("root-park", "tower", CrudAssetPermission.read).contextWrite(tenantAccess()))
                .assertNext(rows -> assertEquals(Set.of("room", "tower"), rows.stream()
                        .map(row -> row.getId()).collect(java.util.stream.Collectors.toSet()))).verifyComplete();
        StepVerifier.create(scope.space("root-park", "room", CrudAssetPermission.read).contextWrite(tenantAccess()))
                .expectNextMatches(row -> "101".equals(row.getName())).verifyComplete();
        StepVerifier.create(scope.space("root-park", "foreign", CrudAssetPermission.read).contextWrite(tenantAccess()))
                .expectError(org.hswebframework.web.exception.BusinessException.class).verify();
        StepVerifier.create(service.tree("root-other").contextWrite(tenantAccess()))
                .expectError(AccessDenyException.class).verify();
        for (var action : List.of(CrudAssetPermission.save, CrudAssetPermission.delete)) {
            StepVerifier.create(scope.space("root-park", "room", action).contextWrite(tenantAccess()))
                    .expectError(AccessDenyException.class).verify();
        }
    }

    @Test
    void commandReadsOwnMirrorAndIntersectsAssetAndTenantWithoutCloudTable() {
        add("allowed", "reader", "tenant-a", OrganizationType.project, false);
        add("foreign-tenant", "reader", "tenant-b", OrganizationType.project, false);
        add("forbidden", "someone-else", "tenant-a", OrganizationType.project, false);
        add("deleted", "reader", "tenant-a", OrganizationType.project, true);
        add("external", "reader", "tenant-a", OrganizationType.external, false);
        var count = database.sql("select count(*) as n from information_schema.tables "
            + "where table_schema='public' and table_name='s_organization'")
            .map((row, meta) -> row.get("n", Long.class)).one().block();
        assertEquals(0L, count);

        StepVerifier.create(command().map(PropertyOrganizationInfo::getId).collectList()
                .contextWrite(tenantAccess()))
            .assertNext(ids -> {
                assertEquals(2, ids.size());
                assertEquals(Set.of("root-allowed", "root-external"), Set.copyOf(ids));
            }).verifyComplete();
        // 归属在下一次命令即时生效，不在报修中维护第二套项目镜像或缓存授权列表。
        cloudAssets.put("allowed", asset("allowed", "reader", "tenant-b"));
        cloudAssets.put("external", asset("external", "reader", "tenant-b"));
        StepVerifier.create(command().contextWrite(tenantAccess()))
            .verifyComplete();
    }

    @Test
    void emptyAndDeniedProjectsStayEmptyAndMissingContextIsRejected() {
        StepVerifier.create(command().contextWrite(tenantAccess()))
            .verifyComplete();
        add("forbidden", "someone-else", "tenant-a", OrganizationType.project, false);
        var request = new QueryPropertySpacesCommand(); request.setProjectId("root-forbidden");
        StepVerifier.create(directory.spaces(request).contextWrite(access())
            .contextWrite(TenantHolder.makeCurrent("tenant-a"))).expectError(AccessDenyException.class).verify();
        StepVerifier.create(directory.projects(new QueryPropertyProjectsCommand()).contextWrite(access()))
            .expectError(AccessDenyException.class).verify();
    }

    @Test
    void exactProjectCheckKeepsAssetTenantAndDeletionBoundaries() {
        add("allowed", "reader", "tenant-a", OrganizationType.project, false);
        add("foreign", "reader", "tenant-b", OrganizationType.project, false);
        add("denied", "someone-else", "tenant-a", OrganizationType.project, false);
        add("deleted", "reader", "tenant-a", OrganizationType.project, true);
        add("external", "reader", "tenant-a", OrganizationType.external, false);
        StepVerifier.create(directory.assertProject("root-allowed").contextWrite(access())
            .contextWrite(TenantHolder.makeCurrent("tenant-a"))).verifyComplete();
        StepVerifier.create(directory.assertProject("root-external").contextWrite(access())
            .contextWrite(TenantHolder.makeCurrent("tenant-a"))).verifyComplete();
        for (String id : List.of("root-foreign", "root-denied")) {
            StepVerifier.create(directory.assertProject(id).contextWrite(access())
                .contextWrite(TenantHolder.makeCurrent("tenant-a"))).expectError(AccessDenyException.class).verify();
        }
        for (String id : List.of("root-deleted", "missing", "allowed")) {
            StepVerifier.create(directory.assertProject(id).contextWrite(access())
                .contextWrite(TenantHolder.makeCurrent("tenant-a")))
                .expectError(org.hswebframework.web.exception.BusinessException.class).verify();
        }
        StepVerifier.create(directory.assertProject("root-allowed").contextWrite(access())).expectError(AccessDenyException.class).verify();
    }

    @Test
    void userMirrorFiltersRealAssetsBeforePagingCountsAndCommandWithoutCloudUserTable() {
        addUser("a-forbidden", "someone-else", "tenant-a");
        addUser("b-allowed", "reader", "tenant-a");
        addUser("c-allowed", "reader", "tenant-a");
        addUser("d-foreign", "reader", "tenant-b");
        var absent = database.sql("select count(*) as n from information_schema.tables "
            + "where table_schema='public' and table_name='s_user'")
            .map((row, meta) -> row.get("n", Long.class)).one().block();
        assertEquals(0L, absent);
        var query = new QueryParamEntity(); query.setPageSize(1); query.setPageIndex(1);
        query.orderBy("id");
        var page = userService.query(query).contextWrite(tenantAccess()).block(OrganizationPersistenceTest.TIMEOUT);
        assertEquals(2, page.getTotal());
        assertEquals("c-allowed", page.getData().get(0).getId());
        var command = new QueryPropertyUsersCommand();
        StepVerifier.create(CommandSupportManagerProviders.getCommandSupport(QueryPropertyUsersCommand.SERVICE_ID)
            .flatMapMany(support -> support.execute(command)).map(user -> user.getId()).collectList()
            .contextWrite(tenantAccess()))
            .assertNext(ids -> assertEquals(Set.of("b-allowed", "c-allowed"), Set.copyOf(ids)))
            .verifyComplete();
        var denied = QueryParamEntity.newQuery().where("id", "a-forbidden").getParam();
        assertEquals(0, userService.query(denied).contextWrite(tenantAccess())
            .block(OrganizationPersistenceTest.TIMEOUT).getTotal());
        when(assets.getAssets(any(AssetType.class), anyCollection()))
            .thenReturn(Flux.error(new IllegalStateException("asset service unavailable")));
        StepVerifier.create(userService.query(new QueryParamEntity()).contextWrite(tenantAccess()))
            .expectErrorMessage("asset service unavailable").verify();
    }

    private String standalone;

    @org.junit.jupiter.api.BeforeEach
    void useStandalone() {
        standalone = System.setProperty("property.standalone", "true");
    }

    @org.junit.jupiter.api.AfterEach
    void restoreMode() {
        if (standalone == null) System.clearProperty("property.standalone");
        else System.setProperty("property.standalone", standalone);
    }

    @Test
    void applicationUserDirectoryDoesNotRequireTenantSelectionAndKeepsAssetPermissions() {
        addUser("allowed", "reader", "tenant-a");
        addUser("forbidden", "other", "tenant-a");
        var ordinary = access();
        Authentication authentication = ordinary.get(Authentication.class);
        var activation = AssetScopeActivation.activate(authentication,
            authentication.getDimensions().stream()
                .filter(dimension -> "business_application".equals(dimension.getType().getId()))
                .findFirst().orElseThrow(), Map.of("user", AssetScopeStrategy.IGNORE));
        assertTrue(activation.context().contains("business_application"), activation.context().toString());
        var request = new QueryPropertyUsersCommand();
        request.setIds(List.of("allowed", "forbidden"));
        System.setProperty("property.standalone", "false");
        StepVerifier.create(directory.users(request).contextWrite(activation.write()).contextWrite(ordinary))
                .expectError(AccessDenyException.class).verify();
        StepVerifier.create(scope.projects().contextWrite(activation.write()).contextWrite(ordinary))
                .expectError(AccessDenyException.class).verify();
        System.setProperty("property.standalone", "true");
        // IGNORE 仅表示应用没有额外收窄 user，原创建人资产权限仍然生效。
        StepVerifier.create(directory.users(request).map(user -> user.getId()).collectList()
                .contextWrite(activation.write()).contextWrite(ordinary))
            .assertNext(ids -> assertEquals(List.of("allowed"), ids)).verifyComplete();

        StepVerifier.create(directory.users(request).contextWrite(ordinary))
            .expectError(AccessDenyException.class).verify();
        StepVerifier.create(directory.users(request)
                .contextWrite(AssetScopeContext.write(AssetScope.of("business_application", "forged")))
                .contextWrite(ordinary))
            .expectError(AccessDenyException.class).verify();
        // 同时显式选择租户时继续取交集，不因应用入口放宽跨租户可见范围。
        StepVerifier.create(directory.users(request).contextWrite(TenantHolder.makeCurrent("tenant-b"))
                .contextWrite(activation.write()).contextWrite(ordinary))
            .verifyComplete();
    }

    @Test
    void applicationUserDirectoryIntersectsApplicationCeilingWithOrdinaryUserPermission() {
        addUser("allowed", "reader", "tenant-a");
        addUser("other-application", "reader", "tenant-b");
        addUser("forbidden", "other", "tenant-a");
        var ordinary = access();
        Authentication authentication = ordinary.get(Authentication.class);
        var application = authentication.getDimensions().stream()
            .filter(dimension -> "business_application".equals(dimension.getType().getId()))
            .findFirst().orElseThrow();
        var activation = AssetScopeActivation.activate(authentication, application,
            Map.of("user", AssetScopeStrategy.SELECT));
        // 只替换远端应用范围物化；真实 ScopedAssetsHolder 与 TenantAssetsHolder 计算权限交集。
        var registration = AssetsHolderHolder.registerScopeMaterializers(new AssetScopeMaterializers(List.of(
            new AssetScopeMaterializer() {
                public String getScopeType() { return "business_application"; }
                public Mono<AssetScopeConstraint> materialize(AssetScopeMaterialization request) {
                    assertEquals(application.getId(), request.grant().getScope().id());
                    return Mono.just(AssetScopeConstraint.candidateOnly(
                        new TenantAssetsHolder(List.of("tenant-a"), assets)));
                }
            })));
        try {
            StepVerifier.create(directory.users(new QueryPropertyUsersCommand())
                    .map(user -> user.getId()).collectList()
                    .contextWrite(activation.write()).contextWrite(ordinary))
                .assertNext(ids -> assertEquals(List.of("allowed"), ids)).verifyComplete();
        } finally {
            registration.dispose();
        }
    }

    @Test
    void projectDirectoryUsesBoundSpaceAndIntersectsOrganizationAndUserAccessBeforePaging() {
        var controller = new PropertySpaceController(mock(PropertySpaceService.class), scope,
            mock(SpaceSyncService.class), new PropertyEmployeeCommandSupport(persons, scope));
        add("park", "reader", "tenant-a", null, false);
        add("other", "reader", "tenant-a", null, false);
        for (var id : List.of("engineering", "restricted")) {
            var org = new PropertyOrganizationEntity();
            org.setId(id); org.setName(id); org.setParentId("park"); org.setVersion(0L); org.setDeleted(false);
            organizations.insert(org).block(OrganizationPersistenceTest.TIMEOUT);
            cloudAssets.put(id, asset(id, id.equals("restricted") ? "other" : "reader", "tenant-a"));
        }
        var orgs = controller.projectOrganizations("root-park").contextWrite(tenantAccess()).block(OrganizationPersistenceTest.TIMEOUT);
        assertEquals(Set.of(new DirectoryOption("park", "park"), new DirectoryOption("engineering", "engineering")),
            Set.copyOf(orgs));
        var page = controller.projectEmployees("root-park", null, 1, 1)
            .contextWrite(tenantAccess()).block(OrganizationPersistenceTest.TIMEOUT);
        assertEquals(2, page.getTotal());
        assertEquals(1, page.getPageIndex());
        assertEquals(1, page.getPageSize());
        assertEquals(List.of(new DirectoryOption("staff-b", "staff-b")), page.getData());
        var filtered = controller.projectEmployees("root-park", " ff-a ", 0, 20)
            .contextWrite(tenantAccess()).block(OrganizationPersistenceTest.TIMEOUT);
        assertEquals(List.of(new DirectoryOption("staff-a", "staff-a")), filtered.getData());
        StepVerifier.create(controller.projectEmployees("park", null, 0, 20).contextWrite(tenantAccess()))
            .expectError(org.hswebframework.web.exception.BusinessException.class).verify();
        cloudAssets.put("park", asset("park", "other", "tenant-a"));
        StepVerifier.create(controller.projectOrganizations("root-park").contextWrite(tenantAccess()))
            .expectError(AccessDenyException.class).verify();
        StepVerifier.create(controller.projectEmployees("root-park", null, 0, 20).contextWrite(tenantAccess()))
            .expectError(AccessDenyException.class).verify();
    }

    private void addUser(String id, String creator, String tenant) {
        var row = new PropertyUserEntity(); row.setId(id); row.setName(id); row.setUsername(id);
        row.setStatus((byte) 1); row.setAccountType("user");
        row.setVersion(0L); row.setDeleted(false);
        users.save(row).block(OrganizationPersistenceTest.TIMEOUT);
        cloudAssets.put(id, new DefaultAsset(id, id, AssetType.of("user"))
            .withOption("creatorId", creator).withOption("tenantId", tenant));
    }

    private Flux<PropertyOrganizationInfo> command() {
        return CommandSupportManagerProviders.getCommandSupport(QueryPropertyProjectsCommand.SERVICE_ID)
            .flatMapMany(support -> support.execute(new QueryPropertyProjectsCommand()));
    }

    private Context tenantAccess() {
        return access().putAll(TenantHolder.makeCurrent("tenant-a").readOnly());
    }

    private Context access() {
        var user = new SimpleUser(); user.setId("reader");
        var auth = new SimpleAuthentication(); auth.setUser(user);
        // 应用账号可能有七个非组织维度；原 SQL 注入会构造空组织目标，批量资产校验不依赖该分支。
        auth.setDimensions(java.util.stream.IntStream.range(0, 7)
            .mapToObj(i -> (org.hswebframework.web.authorization.Dimension)
                org.hswebframework.web.authorization.simple.SimpleDimension.of("app-" + i, "app",
                    new org.hswebframework.web.authorization.DimensionType() {
                        public String getId() { return "business_application"; }
                        public String getName() { return "application"; }
                    }, Map.of())).toList());
        return Context.of(Authentication.class, auth, AssetsHolder.class, new CreatorAssetsHolder(user, assets));
    }

    private void add(String id, String creator, String tenant, OrganizationType type, boolean deleted) {
        var row = new PropertyOrganizationEntity(); row.setId(id); row.setName(id);
        row.setOrganizationType(type); row.setVersion(0L); row.setDeleted(deleted);
        organizations.save(row).block(OrganizationPersistenceTest.TIMEOUT);
        cloudAssets.put(id, asset(id, creator, tenant));
        var rootId = "root-" + id;
        spaces.insert(SpaceSnapshot.from(List.of(SpaceSnapshotTest.node(rootId, null, id))).get(rootId))
            .block(OrganizationPersistenceTest.TIMEOUT);
        var binding = new PropertySpaceBindingEntity();
        binding.setId(rootId);
        binding.setOrganizationId(id);
        binding.setVersion(0L);
        binding.setDeleted(false);
        bindings.insert(binding).block(OrganizationPersistenceTest.TIMEOUT);
        cloudAssets.put(rootId, new DefaultAsset(rootId, id, ArchiveScope.SPACE)
            .withOption("creatorId", creator).withOption("tenantId", tenant));
    }

    private Asset asset(String id, String creator, String tenant) {
        return new DefaultAsset(id, id, ArchiveScope.ORGANIZATION)
            .withOption("creatorId", creator).withOption("tenantId", tenant);
    }

    @Import({OrganizationPersistenceTest.Config.class, PropertyDirectoryCommandSupport.class, PropertyUserScope.class,
        PropertyUserService.class, PropertyEmployeeCommandSupport.class, UserOrganizationTerm.class})
    static class Config {
        // 外部 SaaS 用户命令用真实 Holder 和 Cloud 资产夹具求值；本测试库仍无 s_user。
        // 统一条件注入及 SDK 响应边界另由 SaasUserSourceTest 验证。
        @Bean SaasPersonSource persons() {
            return new SaasPersonSource() {
                @Override public Flux<org.jetlinks.pro.property.base.user.PropertyEmployeeInfo> employees(
                        Set<String> orgs, java.util.Collection<String> ids) {
                    assertEquals(Set.of("park"), orgs);
                    return Flux.just("staff-a", "staff-b").map(id ->
                        new org.jetlinks.pro.property.base.user.PropertyEmployeeInfo(id, id, null,
                            List.of("park"), "login", List.of("login-" + id)));
                }
            };
        }
        @Bean SaasUserSource userSource() {
            return new SaasUserSource() {
                @Override protected Mono<org.hswebframework.web.api.crud.entity.PagerResult<org.jetlinks.sdk.server.auth.UserInfo>> authorizedPage(QueryParamEntity query) {
                    var candidateIds = Flux.fromIterable(query.getTerms()).expand(term -> Flux.fromIterable(term.getTerms()))
                        .filter(term -> "id".equals(term.getColumn()) && "in".equals(term.getTermType()))
                        .next().flatMapMany(term -> Flux.fromIterable((List<?>)term.getValue()).map(String::valueOf));
                    return org.jetlinks.pro.assets.AssetsHolder.filterAssets(candidateIds,
                            AssetType.of("user"), id -> id, org.jetlinks.pro.assets.crud.CrudAssetPermission.read)
                        .map(id -> { var user = new org.jetlinks.sdk.server.auth.UserInfo(); user.setId(id); return user; })
                        .collectList().map(rows -> org.hswebframework.web.api.crud.entity.PagerResult.of(rows.size(), rows, query));
                }
            };
        }
        @Bean AssetManager assets() { return mock(AssetManager.class); }
    }
}
