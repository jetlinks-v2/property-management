package org.jetlinks.pro.property.base.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.property.base.entity.*;
import org.jetlinks.pro.property.base.user.UserOrganizationTerm;
import org.jetlinks.sdk.server.auth.UserDetail;
import org.jetlinks.sdk.server.auth.OrganizationInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 使用真实 PostgreSQL/事务/ORM 验证镜像与身份隔离；来源仅替换命令边界。 */
@SpringBootTest(
        classes = UserPersistenceTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class UserPersistenceTest {
    static final Duration WAIT = Duration.ofSeconds(20);

    @org.springframework.test.context.DynamicPropertySource
    static void database(org.springframework.test.context.DynamicPropertyRegistry registry) {
        OrganizationPersistenceTest.database(registry);
    }

    @Autowired ReactiveRepository<PropertyUserEntity, String> users;
    @Autowired ReactiveRepository<PropertyUserOrganizationEntity, String> orgs;
    @Autowired ReactiveRepository<UserSyncStateEntity, String> states;
    @Autowired ReactiveRepository<PropertyOrganizationEntity, String> tree;
    @Autowired PropertyUserService service;
    @Autowired UserSyncService sync;
    @Autowired UserSyncWriter writer;
    @Autowired SaasUserSource source;

    @BeforeEach
    void resetData() {
        users.deleteById(users.createQuery().fetch().map(PropertyUserEntity::getId)).block(WAIT);
        orgs.deleteById(orgs.createQuery().fetch().map(PropertyUserOrganizationEntity::getId))
                .block(WAIT);
        states.deleteById(UserSyncService.STATE_ID).block(WAIT);
        tree.deleteById(tree.createQuery().fetch().map(PropertyOrganizationEntity::getId))
                .block(WAIT);
        reset(source);
        when(source.find(anyString())).thenReturn(Mono.just(Optional.empty()));
        when(source.authorizedIds(anyList())).thenAnswer(call ->
            AssetsHolder.filterAssets(Flux.fromIterable(call.<List<String>>getArgument(0))
                .map(id -> { var row = new PropertyUserEntity(); row.setId(id); return row; }),
                org.jetlinks.pro.assets.AssetType.of("user"), PropertyUserEntity::getId,
                org.jetlinks.pro.assets.crud.CrudAssetPermission.read).map(PropertyUserEntity::getId));
    }

    @Test
    void thousandsOfNewUsersFitPostgresBindLimit() {
        var existing = user("existing-owner");
        snapshot(existing);
        sync.synchronize().block(WAIT);
        var batch = new LinkedHashMap<String, UserDetail>();
        batch.put(existing.getId(), existing);
        for (int index = 0; index < 4087; index++) {
            var added = user(String.format("owner-%05d", index));
            batch.put(added.getId(), added);
        }
        when(source.fetchAll()).thenReturn(Mono.just(batch));
        var result = sync.synchronize().block(Duration.ofSeconds(60));
        assertEquals(4087, result.added());
        assertEquals(4088, users.createQuery().count().block(WAIT));
        assertEquals("succeeded", sync.status().block(WAIT).status());
    }

    @Test
    void deletionNeedsExplicitRecheckAndRestoration() {
        snapshot(user("a"), user("b"));
        sync.synchronize().block(WAIT);
        snapshot(user("a"));
        when(source.find("b")).thenReturn(Mono.just(Optional.of(user("b"))));
        assertEquals(0, sync.synchronize().block(WAIT).deleted());
        assertFalse(users.findById("b").block(WAIT).getDeleted());
        when(source.find("b")).thenReturn(Mono.just(Optional.empty()));
        assertEquals(1, sync.synchronize().block(WAIT).deleted());
        assertTrue(users.findById("b").block(WAIT).getDeleted());
        snapshot(user("a"), user("b"), user("new-b"));
        sync.synchronize().block(WAIT);
        assertFalse(users.findById("b").block(WAIT).getDeleted());
    }

    @Test
    void failedRecheckAndEmptySourceRetainSnapshotAndSuccessTime() {
        snapshot(user("a"), user("b"));
        sync.synchronize().block(WAIT);
        Long previous = sync.status().block(WAIT).lastSuccessTime();
        snapshot(user("a"));
        when(source.find("b")).thenReturn(Mono.error(new IllegalStateException("timeout")));
        StepVerifier.create(sync.synchronize()).expectError().verify(WAIT);
        assertFalse(users.findById("b").block(WAIT).getDeleted());
        assertEquals(previous, sync.status().block(WAIT).lastSuccessTime());
        snapshot();
        StepVerifier.create(sync.synchronize()).expectError().verify(WAIT);
        assertEquals(2, users.createQuery().where("deleted", false).count().block(WAIT));
        assertFalse(sync.status().block(WAIT).running());
        assertEquals("failed", sync.status().block(WAIT).status());
    }

    @Test
    void transactionRollsBackWholeRoundAndRejectsExpiredLease() {
        String task = sync.acquire().block(WAIT);
        // 超长路径仅在写入关联表时触发 PostgreSQL 错误，确保前面已写入的用户也回滚。
        var nodes = new ArrayList<PropertyOrganizationEntity>();
        for (int i = 0; i < 40; i++) {
            var node = new PropertyOrganizationEntity();
            node.setId("org-" + i);
            node.setName("长".repeat(60));
            node.setParentId(i == 0 ? null : "org-" + (i - 1));
            node.setVersion(0L);
            node.setDeleted(false);
            nodes.add(node);
        }
        tree.insertBatch(nodes).block(WAIT);
        var invalid = user("b");
        var org = new OrganizationInfo();
        org.setId("org-39");
        org.setName("部门");
        invalid.setOrgList(List.of(org));
        var snapshot = new LinkedHashMap<String, UserDetail>();
        snapshot.put("a", user("a"));
        snapshot.put("b", invalid);
        StepVerifier.create(writer.apply(task, snapshot, Set.of())).expectError().verify(WAIT);
        assertEquals(0, users.createQuery().count().block(WAIT));
        states.createUpdate()
                .set("leaseUntil", 0L)
                .where("id", UserSyncService.STATE_ID)
                .execute()
                .block(WAIT);
        StepVerifier.create(writer.apply(task, Map.of("a", user("a")), Set.of()))
                .expectErrorMatches(
                        error -> error instanceof BusinessException e && e.getStatus() == 409)
                .verify(WAIT);
        assertEquals(0, users.createQuery().count().block(WAIT));
    }

    @Test
    void permissionsApplyBeforePaging() {
        snapshot(user("a"), user("b"), user("c"));
        sync.synchronize().block(WAIT);
        var query = new QueryParamEntity();
        query.setPageSize(1);
        query.orderBy("id");
        var page = service.query(query).contextWrite(access(Set.of("b", "c"))).block(WAIT);
        assertEquals(2, page.getTotal());
        assertEquals("b", page.getData().get(0).getId());
        assertEquals(0, service.query(query).contextWrite(access(Set.of())).block(WAIT).getTotal());
        StepVerifier.create(service.query(query))
                .expectError(
                        org.hswebframework.web.authorization.exception.UnAuthorizedException.class)
                .verify(WAIT);
    }

    @Test
    void directOrganizationExistsFilterIgnoresEndedRelations() {
        var a = user("a");
        var org = new OrganizationInfo();
        org.setId("park");
        org.setName("园区");
        a.setOrgList(List.of(org));
        snapshot(a, user("b"));
        sync.synchronize().block(WAIT);
        var query = new QueryParamEntity();
        query.and("id", "property-user-org", Map.of("orgId$in", List.of("park")));
        var page = service.query(query).contextWrite(access(Set.of("a", "b"))).block(WAIT);
        assertEquals(1, page.getTotal());
        assertEquals("a", page.getData().get(0).getId());
        assertEquals("park", page.getData().get(0).getOrgList().get(0).getOrgId());
        snapshot(user("a"), user("b"));
        sync.synchronize().block(WAIT);
        assertEquals(
                0,
                service.query(query).contextWrite(access(Set.of("a", "b"))).block(WAIT).getTotal());
        assertEquals(1, orgs.createQuery().where("deleted", true).count().block(WAIT));
    }

    @Test
    void concurrentSyncHasOneOwnerAndIgnoresCallerContext() throws InterruptedException {
        var gate = Sinks.<Map<String, UserDetail>>one();
        var started = new java.util.concurrent.CountDownLatch(1);
        when(source.fetchAll())
                .thenReturn(
                        Mono.deferContextual(
                                context -> {
                                    assertFalse(context.hasKey("caller"));
                                    started.countDown();
                                    return gate.asMono();
                                }));
        var first = sync.synchronize().contextWrite(Context.of("caller", "restricted")).toFuture();
        assertTrue(started.await(20, java.util.concurrent.TimeUnit.SECONDS));
        StepVerifier.create(sync.synchronize())
                .expectErrorMatches(
                        error -> error instanceof BusinessException e && e.getStatus() == 409)
                .verify(WAIT);
        gate.tryEmitValue(new LinkedHashMap<>(Map.of("a", user("a"))));
        first.join();
        assertFalse(sync.status().block(WAIT).running());
    }

    static UserDetail user(String id) {
        var user = new UserDetail();
        user.setId(id);
        user.setUsername("account-" + id);
        user.setName("同名用户");
        user.setType("user");
        user.setStatus((byte) 1);
        return user;
    }

    void snapshot(UserDetail... values) {
        when(source.fetchAll())
                .thenAnswer(
                        call -> {
                            var map = new LinkedHashMap<String, UserDetail>();
                            Arrays.stream(values).forEach(user -> map.put(user.getId(), user));
                            return Mono.just(map);
                        });
    }

    Context access(Set<String> allowed) {
        var holder = mock(AssetsHolder.class);
        when(holder.filter(any(Flux.class), any(org.jetlinks.pro.assets.AssetType.class), any(), any(org.jetlinks.pro.assets.AssetPermission[].class)))
            .thenAnswer(call -> call.<Flux<PropertyUserEntity>>getArgument(0)
                .filter(row -> allowed.contains(row.getId())));
        doAnswer(call -> allowed.containsAll(call.getArgument(1))
                ? Mono.empty() : Mono.error(new AccessDenyException.NoStackTrace()))
            .when(holder).assertPermission(eq("user"), anyCollection(), any());
        var user = new SimpleUser();
        user.setId("tester");
        user.setUsername("测试人员");
        var auth = new SimpleAuthentication();
        auth.setUser(user);
        return Context.of(AssetsHolder.class, holder, Authentication.class, auth)
                .putAll(org.jetlinks.pro.tenant.holder.TenantHolder.makeCurrent("tenant-a").readOnly());
    }

    @Import({
        OrganizationPersistenceTest.Config.class,
        PropertyUserService.class,
        PropertyUserScope.class,
        UserSyncWriter.class,
        UserSyncService.class,
        UserOrganizationTerm.class
    })
    static class Config {
        @Bean
        org.jetlinks.pro.assets.AssetManager assets() {
            return OrganizationPersistenceTest.Config.tenantAssets();
        }

        @Bean
        SaasUserSource userSource() {
            return mock(SaasUserSource.class);
        }
    }
}
