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
import org.jetlinks.pro.property.base.user.UserIdentity;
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
    @Autowired PropertyMarkingImportService markings;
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
    void organizationWorkbookUsesVisiblePathsAndUpdatesOnlyTheSelectedRows() throws Exception {
        var parent = new PropertyOrganizationEntity();
        parent.setId("division");
        parent.setName("茶园");
        parent.setVersion(0L);
        parent.setDeleted(false);
        var child = new PropertyOrganizationEntity();
        child.setId("site");
        child.setParentId("division");
        child.setName("5G园区");
        child.setVersion(0L);
        child.setDeleted(false);
        tree.insertBatch(List.of(parent, child)).block(WAIT);

        var context = access(Set.of());
        var holder = context.get(AssetsHolder.class);
        when(holder.filter(any(Flux.class), eq(PropertyOrganizationService.ORGANIZATION), any(),
                any(org.jetlinks.pro.assets.AssetPermission[].class))).thenAnswer(call -> {
                    var permission = call.getArgument(3);
                    if (permission == org.jetlinks.pro.assets.crud.CrudAssetPermission.save)
                        return call.<Flux<Map<String, Object>>>getArgument(0)
                                .filter(row -> row.get("organizationId").equals("site"));
                    return call.getArgument(0);
                });
        when(holder.assertPermission(eq("organization"), anyCollection(), any()))
                .thenAnswer(call -> Set.of("site").containsAll(call.<Collection<String>>getArgument(1))
                        ? Mono.empty() : Mono.error(new AccessDenyException.NoStackTrace()));
        var template = markings.organizationTemplate().contextWrite(context).block(WAIT);
        assertEquals(1, template.data().rows().size());
        assertEquals("茶园 / 5G园区", template.data().rows().get(0).get("organizationPath"));
        assertEquals(List.of("项目", "外协单位"), template.options().get("newOrganizationType"));
        var file = mock(org.springframework.http.codec.multipart.FilePart.class);
        when(file.filename()).thenReturn("organizations.xlsx");
        try (var book = readWorkbook(template)) {
            var sheet = book.getSheetAt(0);
            int field = template.data().columns().indexOf("newOrganizationType");
            sheet.getRow(1).getCell(field, org.apache.poi.ss.usermodel.Row.MissingCellPolicy.CREATE_NULL_AS_BLANK)
                    .setCellValue("外协单位");
            int idColumn = template.data().columns().indexOf("organizationId");
            sheet.getRow(1).createCell(idColumn).setCellValue("division");
            setWorkbook(file, book);
            StepVerifier.create(markings.importOrganizations(file).contextWrite(context))
                    .expectErrorSatisfies(error -> {
                        var business = assertInstanceOf(BusinessException.class, error);
                        assertEquals(403, business.getStatus());
                        assertEquals(2, business.getArgs()[0]);
                    })
                    .verify(WAIT);
            sheet.getRow(1).createCell(idColumn).setCellValue("site");
            setWorkbook(file, book);
            assertEquals(1, markings.importOrganizations(file).contextWrite(context).block(WAIT).count());
        }
        assertEquals(org.jetlinks.pro.property.base.organization.OrganizationType.external,
                tree.findById("site").block(WAIT).getOrganizationType());
        assertNull(tree.findById("division").block(WAIT).getOrganizationType());
    }

    @Test
    void identityWorkbookPrefillsAuthorizedUsersAndRollsBackStaleRows() throws Exception {
        snapshot(user("a"), user("b"), user("hidden"));
        sync.synchronize().block(WAIT);
        var context = access(Set.of("a", "b"));
        var template = markings.userTemplate().contextWrite(context).block(WAIT);
        assertEquals(List.of("a", "b"),
                template.data().rows().stream().map(row -> row.get("identityUserId")).toList());
        var file = mock(org.springframework.http.codec.multipart.FilePart.class);
        when(file.filename()).thenReturn("identities.xlsx");
        try (var book = readWorkbook(template)) {
            var sheet = book.getSheetAt(0);
            var column = template.data().columns().indexOf("newIdentity");
            assertTrue(sheet.getDataValidations().stream().anyMatch(validation ->
                    validation.getRegions().getCellRangeAddresses()[0].getFirstColumn() == column));
            sheet.getRow(1).getCell(column, org.apache.poi.ss.usermodel.Row.MissingCellPolicy.CREATE_NULL_AS_BLANK)
                    .setCellValue("客户和员工");
            sheet.getRow(2).getCell(column, org.apache.poi.ss.usermodel.Row.MissingCellPolicy.CREATE_NULL_AS_BLANK)
                    .setCellValue("员工");
            int versionColumn = template.data().columns().indexOf("version");
            sheet.getRow(2).createCell(versionColumn).setCellValue("9");
            setWorkbook(file, book);
            StepVerifier.create(markings.importUsers(file).contextWrite(context))
                    .expectErrorSatisfies(error -> {
                        var business = assertInstanceOf(BusinessException.class, error);
                        assertEquals(409, business.getStatus());
                        assertEquals(3, business.getArgs()[0]);
                    })
                    .verify(WAIT);
            verify(context.get(AssetsHolder.class), times(1))
                    .assertPermission(eq("user"), argThat(ids -> ids.contains("a")), any());
            assertEquals(0L, users.findById("a").block(WAIT).getVersion());

            sheet.getRow(2).getCell(column).setBlank();
            setWorkbook(file, book);
            assertEquals(1, markings.importUsers(file).contextWrite(context).block(WAIT).count());
        }
        assertEquals(List.of(UserIdentity.owner, UserIdentity.employee),
                users.findById("a").block(WAIT).getIdentities());
        assertEquals(0L, users.findById("b").block(WAIT).getVersion());
        assertEquals(0L, users.findById("hidden").block(WAIT).getVersion());
    }

    private static org.apache.poi.ss.usermodel.Workbook readWorkbook(
            org.jetlinks.pro.property.base.excel.ArchiveExcel.Document document) throws java.io.IOException {
        var buffer = org.springframework.core.io.buffer.DataBufferUtils
                .join(org.jetlinks.pro.property.base.excel.ArchiveExcel.write(document)).block(WAIT);
        assertNotNull(buffer);
        var bytes = new byte[buffer.readableByteCount()];
        buffer.read(bytes);
        org.springframework.core.io.buffer.DataBufferUtils.release(buffer);
        return org.apache.poi.ss.usermodel.WorkbookFactory.create(new java.io.ByteArrayInputStream(bytes));
    }

    private static void setWorkbook(org.springframework.http.codec.multipart.FilePart file,
                                    org.apache.poi.ss.usermodel.Workbook workbook) throws java.io.IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        workbook.write(bytes);
        when(file.content()).thenReturn(Flux.defer(() -> Flux.just(
                org.springframework.core.io.buffer.DefaultDataBufferFactory.sharedInstance.wrap(bytes.toByteArray()))));
    }

    @Test
    void thousandsOfNewUsersFitPostgresBindLimitAndKeepLocalIdentities() {
        var existing = user("existing-owner");
        snapshot(existing);
        sync.synchronize().block(WAIT);
        service.updateIdentities(existing.getId(), Set.of(UserIdentity.owner), 0)
                .contextWrite(access(Set.of(existing.getId()))).block(WAIT);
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
        assertTrue(users.findById(existing.getId()).block(WAIT).getOwner());
        assertFalse(users.findById("owner-04086").block(WAIT).getOwner());
        assertEquals("succeeded", sync.status().block(WAIT).status());
    }

    @Test
    void identityAuditStoresDisplayNameAndFallsBackToUsername() {
        snapshot(user("a"));
        sync.synchronize().block(WAIT);
        var context = access(Set.of("a"));
        var actor = (SimpleUser) context.get(Authentication.class).getUser();
        actor.setUsername("pm_account");
        actor.setName("超级管理员");

        var saved =
                service.updateIdentities("a", Set.of(UserIdentity.owner), 0)
                        .contextWrite(context)
                        .block(WAIT);
        assertEquals("超级管理员", saved.getModifierName());
        assertEquals("超级管理员", users.findById("a").block(WAIT).getModifierName());

        actor.setName(" ");
        saved = service.updateIdentities("a", Set.of(), 1).contextWrite(context).block(WAIT);
        assertEquals("pm_account", saved.getModifierName());
    }

    @Test
    void legacyAuditNamesResolveInDetailAndPageWithoutChangingStoredSnapshots() {
        var actor = user("actor");
        actor.setName("超级管理员");
        snapshot(user("a"), user("b"), user("c"), user("d"), actor);
        sync.synchronize().block(WAIT);
        for (String id : List.of("a", "b", "c")) {
            users.createUpdate()
                    .set("modifierId", "actor")
                    .set("modifierName", id.equals("a") ? "account-actor" : "历史姓名")
                    .where("id", id)
                    .execute()
                    .block(WAIT);
        }
        users.createUpdate().setNull("modifierName").where("id", "c").execute().block(WAIT);
        users.createUpdate()
                .set("modifierId", "missing")
                .set("modifierName", "原账号")
                .where("id", "d")
                .execute()
                .block(WAIT);

        // 只允许读取目标用户；审计姓名补全不能暴露操作人的账号详情或扩大列表范围。
        var context = access(Set.of("a", "b", "c", "d"));
        assertEquals(
                "超级管理员", service.detail("a").contextWrite(context).block(WAIT).getModifierName());
        var page = service.query(new QueryParamEntity()).contextWrite(context).block(WAIT);
        assertEquals(4, page.getTotal());
        var names =
                page.getData().stream()
                        .collect(
                                java.util.stream.Collectors.toMap(
                                        PropertyUserEntity::getId,
                                        PropertyUserEntity::getModifierName));
        assertEquals("超级管理员", names.get("a"));
        assertEquals("历史姓名", names.get("b"));
        assertEquals("超级管理员", names.get("c"));
        assertEquals("原账号", names.get("d"));
        assertEquals("account-actor", users.findById("a").block(WAIT).getModifierName());
        assertNull(users.findById("c").block(WAIT).getModifierName());
    }

    @Test
    void dualIdentityClearAndSourceRenameNeverOverwriteLocalVersion() {
        var a = user("a");
        a.setTelephone("123");
        a.setEmail("a@example.com");
        snapshot(a, user("b"));
        sync.synchronize().block(WAIT);
        assertEquals(0, sync.synchronize().block(WAIT).updated());
        var saved =
                service.updateIdentities("a", Set.of(UserIdentity.owner, UserIdentity.employee), 0)
                        .contextWrite(access(Set.of("a", "b")))
                        .block(WAIT);
        assertEquals(2, saved.getIdentities().size());
        assertEquals("tester", saved.getModifierId());
        a = user("a");
        a.setName("修改姓名");
        snapshot(a, user("b"));
        sync.synchronize().block(WAIT);
        var updated = service.detail("a").contextWrite(access(Set.of("a"))).block(WAIT);
        assertEquals("修改姓名", updated.getName());
        assertNull(updated.getTelephone());
        assertNull(updated.getEmail());
        assertEquals(2, updated.getIdentities().size());
        assertEquals(1L, updated.getVersion());
        var counts =
                service.counts(new QueryParamEntity())
                        .contextWrite(access(Set.of("a", "b")))
                        .block(WAIT);
        assertEquals(new PropertyUserService.Counts(2, 1, 1, 1), counts);
        saved =
                service.updateIdentities("a", Set.of(), 1)
                        .contextWrite(access(Set.of("a")))
                        .block(WAIT);
        assertTrue(saved.getIdentities().isEmpty());
        assertEquals(2L, saved.getVersion());
    }

    @Test
    void casHasOneWinnerAndDisabledUsersCannotBeMarked() {
        snapshot(user("a"));
        sync.synchronize().block(WAIT);
        var results =
                Flux.merge(
                                service.updateIdentities("a", Set.of(UserIdentity.owner), 0)
                                        .materialize(),
                                service.updateIdentities("a", Set.of(UserIdentity.employee), 0)
                                        .materialize())
                        .contextWrite(access(Set.of("a")))
                        .collectList()
                        .block(WAIT);
        assertEquals(1, results.stream().filter(value -> value.isOnNext()).count());
        assertEquals(
                1,
                results.stream()
                        .filter(
                                value ->
                                        value.getThrowable() instanceof BusinessException e
                                                && e.getStatus() == 409)
                        .count());
        var disabled = user("a");
        disabled.setStatus((byte) 0);
        snapshot(disabled);
        sync.synchronize().block(WAIT);
        var before = users.findById("a").block(WAIT).getIdentities();
        StepVerifier.create(
                        service.updateIdentities("a", Set.of(), 1)
                                .contextWrite(access(Set.of("a"))))
                .expectErrorMatches(
                        error ->
                                error instanceof BusinessException e
                                        && e.getMessage().contains("disabled"))
                .verify(WAIT);
        assertEquals(before, users.findById("a").block(WAIT).getIdentities());
    }

    @Test
    void deletionNeedsExplicitRecheckAndRestorationPreservesIdentity() {
        snapshot(user("a"), user("b"));
        sync.synchronize().block(WAIT);
        service.updateIdentities("b", Set.of(UserIdentity.owner), 0)
                .contextWrite(access(Set.of("b")))
                .block(WAIT);
        snapshot(user("a"));
        when(source.find("b")).thenReturn(Mono.just(Optional.of(user("b"))));
        assertEquals(0, sync.synchronize().block(WAIT).deleted());
        assertFalse(users.findById("b").block(WAIT).getDeleted());
        when(source.find("b")).thenReturn(Mono.just(Optional.empty()));
        assertEquals(1, sync.synchronize().block(WAIT).deleted());
        assertTrue(users.findById("b").block(WAIT).getDeleted());
        snapshot(user("a"), user("b"), user("new-b"));
        sync.synchronize().block(WAIT);
        assertEquals(List.of(UserIdentity.owner), users.findById("b").block(WAIT).getIdentities());
        assertTrue(users.findById("new-b").block(WAIT).getIdentities().isEmpty());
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
    void permissionsApplyBeforePagingAndCountsAndRejectForgedDetailOrSave() {
        snapshot(user("a"), user("b"), user("c"));
        sync.synchronize().block(WAIT);
        var query = new QueryParamEntity();
        query.setPageSize(1);
        query.orderBy("id");
        var page = service.query(query).contextWrite(access(Set.of("b", "c"))).block(WAIT);
        assertEquals(2, page.getTotal());
        assertEquals("b", page.getData().get(0).getId());
        assertEquals(
                2, service.counts(query).contextWrite(access(Set.of("b", "c"))).block(WAIT).all());
        assertEquals(0, service.query(query).contextWrite(access(Set.of())).block(WAIT).getTotal());
        StepVerifier.create(service.detail("a").contextWrite(access(Set.of("b"))))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        StepVerifier.create(
                        service.updateIdentities("a", Set.of(UserIdentity.owner), 0)
                                .contextWrite(access(Set.of("b"))))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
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
    void sourceSyncAndIdentityEditDoNotOverwriteEachOther() throws InterruptedException {
        snapshot(user("a"));
        sync.synchronize().block(WAIT);
        var gate = Sinks.<Map<String, UserDetail>>one();
        var started = new java.util.concurrent.CountDownLatch(1);
        when(source.fetchAll())
                .thenReturn(gate.asMono().doOnSubscribe(ignored -> started.countDown()));
        var running = sync.synchronize().toFuture();
        assertTrue(started.await(20, java.util.concurrent.TimeUnit.SECONDS));
        service.updateIdentities("a", Set.of(UserIdentity.owner), 0)
                .contextWrite(access(Set.of("a")))
                .block(WAIT);
        var renamed = user("a");
        renamed.setName("来源新姓名");
        gate.tryEmitValue(new LinkedHashMap<>(Map.of("a", renamed)));
        running.join();
        var row = users.findById("a").block(WAIT);
        assertEquals("来源新姓名", row.getName());
        assertEquals(List.of(UserIdentity.owner), row.getIdentities());
        assertEquals(1L, row.getVersion());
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

    @Test
    void employeeCommandsKeepPagingAssetScopeAndSelfIdentityWithoutDirectoryPermission() {
        snapshot(user("staff"), user("customer"), user("hidden"));
        sync.synchronize().block(WAIT);
        users.createUpdate().set("employee", true).in("id", List.of("staff", "hidden")).execute().block(WAIT);
        when(source.authorizedIds(anyList())).thenAnswer(call ->
                Flux.fromIterable(call.<List<String>>getArgument(0)).filter(id -> Set.of("staff", "customer").contains(id)));
        var provider = new org.jetlinks.pro.property.base.command.PropertyEmployeeCommandSupport(users, orgs, new PropertyUserScope(users, source));
        var command = new org.jetlinks.pro.property.base.command.QueryPropertyEmployeePageCommand();
        command.setQuery(QueryParamEntity.newQuery().is("id", "staff").or().is("id", "hidden").orderByAsc("id").getParam());
        var roundTrip = new org.jetlinks.pro.property.base.command.QueryPropertyEmployeePageCommand();
        roundTrip.with(command.asMap());
        assertEquals(2, roundTrip.getQuery().getTerms().size());
        var page = provider.query(roundTrip).contextWrite(access(Set.of("staff", "customer"))).block(WAIT);
        assertEquals(1, page.getTotal());
        assertEquals("staff", page.getData().get(0).id());
        var self = access(Set.of());
        ((SimpleUser) self.get(Authentication.class).getUser()).setId("staff");
        assertEquals("staff", provider.current(new org.jetlinks.pro.property.base.command.GetCurrentPropertyEmployeeCommand())
                .contextWrite(self).block(WAIT).id());
        users.createUpdate().set("status", 0).where("id", "staff").execute().block(WAIT);
        StepVerifier.create(provider.current(new org.jetlinks.pro.property.base.command.GetCurrentPropertyEmployeeCommand())
                .contextWrite(self)).verifyComplete();
        ((SimpleUser) self.get(Authentication.class).getUser()).setId("customer");
        StepVerifier.create(provider.current(new org.jetlinks.pro.property.base.command.GetCurrentPropertyEmployeeCommand())
                .contextWrite(self)).verifyComplete();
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
        return Context.of(AssetsHolder.class, holder, Authentication.class, auth);
    }

    @Import({
        OrganizationPersistenceTest.Config.class,
        PropertyUserService.class,
        PropertyUserScope.class,
        PropertyMarkingImportService.class,
        UserSyncWriter.class,
        UserSyncService.class,
        UserOrganizationTerm.class
    })
    static class Config {
        @Bean
        SaasUserSource userSource() {
            return mock(SaasUserSource.class);
        }
    }
}
