package org.jetlinks.pro.property.base.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.property.base.command.PropertyCustomerCommandSupport;
import org.jetlinks.pro.property.base.command.QueryPropertyCustomersCommand;
import org.jetlinks.pro.property.base.customer.CustomerRequests;
import org.jetlinks.pro.property.base.entity.*;
import org.jetlinks.pro.property.base.organization.OrganizationType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;

/** 真实 PostgreSQL、事务、项目行锁及 AssetsHolder 边界；仅外部资产授权结果替换。 */
@SpringBootTest(
        classes = CustomerPersistenceTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class CustomerPersistenceTest {
    private static final Duration WAIT = Duration.ofSeconds(20);

    @org.springframework.test.context.DynamicPropertySource
    static void database(org.springframework.test.context.DynamicPropertyRegistry registry) {
        OrganizationPersistenceTest.database(registry);
    }

    @Autowired PropertyCustomerService service;
    @Autowired PropertyCustomerCommandSupport directory;
    @Autowired PropertyDictionaryService dictionary;
    @Autowired PropertyHouseService houseService;
    @Autowired ReactiveRepository<PropertyCustomerEntity, String> customers;
    @Autowired ReactiveRepository<PropertyCustomerRelationshipEntity, String> relationships;
    @Autowired ReactiveRepository<PropertyOrganizationEntity, String> organizations;
    @Autowired ReactiveRepository<PropertySpaceEntity, String> spaces;
    @Autowired ReactiveRepository<PropertySpaceBindingEntity, String> bindings;
    @Autowired ReactiveRepository<PropertyHouseEntity, String> houses;
    @Autowired ReactiveRepository<PropertyUserEntity, String> users;
    @Autowired ReactiveRepository<PropertyDictionaryTypeEntity, String> types;
    @Autowired ReactiveRepository<PropertyDictionaryItemEntity, String> items;

    @BeforeEach
    void prepare() {
        customers
                .deleteById(customers.createQuery().fetch().map(PropertyCustomerEntity::getId))
                .block(WAIT);
        relationships
                .deleteById(
                        relationships
                                .createQuery()
                                .fetch()
                                .map(PropertyCustomerRelationshipEntity::getId))
                .block(WAIT);
        organizations
                .deleteById(
                        organizations.createQuery().fetch().map(PropertyOrganizationEntity::getId))
                .block(WAIT);
        spaces.deleteById(spaces.createQuery().fetch().map(PropertySpaceEntity::getId)).block(WAIT);
        bindings.deleteById(bindings.createQuery().fetch().map(PropertySpaceBindingEntity::getId))
                .block(WAIT);
        houses.deleteById(houses.createQuery().fetch().map(PropertyHouseEntity::getId)).block(WAIT);
        users.deleteById(users.createQuery().fetch().map(PropertyUserEntity::getId)).block(WAIT);
        items.deleteById(items.createQuery().fetch().map(PropertyDictionaryItemEntity::getId))
                .block(WAIT);
        types.deleteById(types.createQuery().fetch().map(PropertyDictionaryTypeEntity::getId))
                .block(WAIT);
        var project = new PropertyOrganizationEntity();
        project.setId("project");
        project.setName("项目");
        project.setDeleted(false);
        project.setVersion(0L);
        project.setOrganizationType(OrganizationType.project);
        organizations.insert(project).block(WAIT);
        var binding = new PropertySpaceBindingEntity();
        binding.setId("root");
        binding.setOrganizationId("project");
        binding.setDeleted(false);
        binding.setVersion(0L);
        bindings.insert(binding).block(WAIT);
        for (String id : List.of("root", "one", "two")) {
            var node = new PropertySpaceEntity(); node.setSpaceKind("root".equals(id) ? ArchiveScope.COMMUNITY : "space-room");
            node.setId(id);
            node.setName(id);
            node.setRootId("root");
            node.setParentId("root".equals(id) ? null : "root");
            node.setFullName("root/" + id);
            node.setDeleted(false);
            node.setLeaf(!"root".equals(id));
            spaces.insert(node).block(WAIT);
            if (!"root".equals(id)) {
                var house = new PropertyHouseEntity();
                house.setId(id);
                house.setRootId("root");
                house.setProjectId("root");
                house.setHouseType("residential");
                house.setHouseState("delivered");
                house.setBillingArea(new BigDecimal("100.00"));
                house.setDeleted(false);
                house.setVersion(0L);
                houses.insert(house).block(WAIT);
            }
        }
        for (String id : List.of("alice", "bob", "company")) {
            var user = new PropertyUserEntity();
            user.setId(id);
            user.setUsername(id);
            user.setName("来源姓名");
            user.setAccountType("user");
            user.setStatus((byte) 1);
            users.insert(user).block(WAIT);
        }
        dictionary
                .createType(
                        new PropertyDictionaryService.TypeRequest(
                                "customer-nature", "客户性质", true, null))
                .contextWrite(all())
                .block(WAIT);
        dictionary
                .createItem(
                        "customer-nature",
                        new PropertyDictionaryService.ItemRequest("owner", "业主", true, null, null))
                .contextWrite(all())
                .block(WAIT);
    }

    @AfterEach
    void cleanCustomerData() {
        relationships
                .deleteById(
                        relationships
                                .createQuery()
                                .fetch()
                                .map(PropertyCustomerRelationshipEntity::getId))
                .block(WAIT);
        customers
                .deleteById(customers.createQuery().fetch().map(PropertyCustomerEntity::getId))
                .block(WAIT);
    }

    @Test
    void communityCannotBeArchivedOrBoundAsARoom() {
        StepVerifier.create(service.create("root", person("alice", "root")).contextWrite(all()))
                .expectErrorMatches(error -> error instanceof BusinessException e
                        && e.getMessage().equals("error.property_archive_house_incomplete"))
                .verify(WAIT);
        assertEquals(0, customers.createQuery().count().block(WAIT));
        StepVerifier.create(houseService.save("root", "root", new PropertyHouseService.HouseWrite(
                0L, "residential", "delivered", BigDecimal.TEN, null, null, null, null, "root"))
                .contextWrite(all()))
                .expectErrorMatches(error -> error instanceof BusinessException e
                        && e.getMessage().equals("error.property_archive_unsupported_space"))
                .verify(WAIT);
        assertFalse(spaces.findById("root").block(WAIT).getLeaf());
        var customer = service.create("root", person("alice", "one")).contextWrite(all()).block(WAIT);
        assertEquals("one", customer.getRelationships().get(0).getSpaceId());
        StepVerifier.create(service.link("root", customer.getId(), link("root")).contextWrite(all()))
                .expectError(BusinessException.class).verify(WAIT);
        assertEquals(0, relationships.createQuery().where("spaceId", "root").count().block(WAIT));
    }

    @Test
    void publishedDirectoryAggregatesOnlyReadableCurrentRelationships() {
        var alice = service.create("root", person("alice", "one")).contextWrite(all()).block(WAIT);
        service.link("root", alice.getId(), link("two")).contextWrite(all()).block(WAIT);
        service.create("root", person("bob", "two")).contextWrite(all()).block(WAIT);
        var query = new QueryPropertyCustomersCommand();
        query.setProjectId("root");
        var rows = directory.query(query).contextWrite(all()).collectList().block(WAIT);
        assertEquals(2, rows.size());
        assertEquals(Set.of("one", "two"), new HashSet<>(rows.stream()
                .filter(row -> "alice".equals(row.getUserId())).findFirst().orElseThrow().getSpaceIds()));
        var restricted = directory.query(query)
                .contextWrite(access(Set.of("one"), Set.of("alice"))).collectList().block(WAIT);
        assertEquals(2, restricted.size());
        assertEquals(Set.of("one", "two"), new HashSet<>(restricted.stream()
                .filter(row -> "alice".equals(row.getUserId())).findFirst().orElseThrow().getSpaceIds()));
        query.setSpaceId("two");
        StepVerifier.create(directory.query(query).contextWrite(access(Set.of("one"), Set.of("alice"))))
                .expectNextCount(2).verifyComplete();
        query.setSpaceId("one");
        var relation = alice.getRelationships().get(0);
        service.deleteRelationship("root", relation.getId(), relation.getVersion()).contextWrite(all()).block(WAIT);
        assertEquals(0, directory.query(query).contextWrite(all()).count().block(WAIT));
    }

    private static CustomerRequests.Link link(String spaceId) {
        var request = new CustomerRequests.Link();
        request.setSpaceId(spaceId);
        request.setNature("owner");
        return request;
    }

    @Test
    void createDeleteReaddRecordsHistoryAndKeepsTheCustomerProfile() {
        long before = System.currentTimeMillis();
        var created =
                service.create("root", person("alice", "one")).contextWrite(all()).block(WAIT);
        var first = created.getRelationships().get(0);
        assertTrue(first.getStartTime() >= before);
        assertNull(first.getEndTime());
        service.deleteRelationship("root", first.getId(), first.getVersion())
                .contextWrite(all())
                .block(WAIT);
        assertEquals(
                0,
                service.query("root", "one", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getTotal());
        var history =
                service.history("root", "one", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT);
        assertEquals(1, history.getTotal());
        assertEquals(first.getId(), history.getData().get(0).getId());
        assertTrue(history.getData().get(0).getEndTime() >= first.getStartTime());
        var stored = relationships.findById(first.getId()).block(WAIT);
        assertTrue(stored.getDeleted());
        assertEquals(stored.getDeletedTime(), stored.getEndTime());
        assertEquals("tester", stored.getModifierId());
        assertFalse(customers.findById(created.getId()).block(WAIT).getDeleted());
        assertEquals(
                1,
                service.profiles("root", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getTotal());
        var again =
                service.create("root", person("alice", "one")).contextWrite(all()).block(WAIT);
        assertEquals(created.getId(), again.getId());
        assertNotEquals(first.getId(), again.getRelationships().get(0).getId());
        assertEquals(
                1,
                service.history("root", "one", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getTotal());
    }

    @Test
    void currentPaginationAndNatureArePerSpaceAndDeleteDoesNotTouchOtherSpaces() {
        tenantNature();
        var created =
                service.create("root", person("alice", "one")).contextWrite(all()).block(WAIT);
        var link = person("alice", "two").link();
        link.setNature("tenant");
        service.link("root", created.getId(), link).contextWrite(all()).block(WAIT);
        var page =
                service.query("root", null, new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT);
        assertEquals(2, page.getTotal());
        assertEquals(2, page.getData().stream().map(row -> row.getRecordId()).distinct().count());
        var tenant = new QueryParamEntity();
        tenant.and("nature", "eq", "tenant");
        assertEquals(
                1,
                service.query("root", null, tenant).contextWrite(all()).block(WAIT).getTotal());
        assertEquals(
                0,
                service.query("root", "one", tenant).contextWrite(all()).block(WAIT).getTotal());
        service.deleteRelationship("root", created.getRelationships().get(0).getId(), 0)
                .contextWrite(all())
                .block(WAIT);
        assertEquals(
                1,
                service.query("root", null, new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getTotal());
        assertEquals(
                "tenant",
                service.query("root", "two", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getData()
                        .get(0)
                        .getRelationships()
                        .get(0)
                        .getNature());
        assertEquals(
                1,
                service.history("root", "one", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getTotal());
    }

    @Test
    void editingSpaceNatureUsesBothVersionsAndRollsBackProfileOnConflict() {
        tenantNature();
        var created =
                service.create("root", person("alice", "one")).contextWrite(all()).block(WAIT);
        service.link("root", created.getId(), person("alice", "two").link())
                .contextWrite(all())
                .block(WAIT);
        var request = person("alice", "one");
        request.setName("本地修改");
        request.setVersion(0L);
        request.setRelationshipId(created.getRelationships().get(0).getId());
        request.setRelationshipVersion(0L);
        request.setNature("tenant");
        service.update("root", created.getId(), request).contextWrite(all()).block(WAIT);
        assertEquals(
                "tenant",
                service.query("root", "one", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getData()
                        .get(0)
                        .getRelationships()
                        .get(0)
                        .getNature());
        assertEquals(
                "owner",
                service.query("root", "two", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getData()
                        .get(0)
                        .getRelationships()
                        .get(0)
                        .getNature());
        request.setVersion(1L);
        request.setName("不能部分保存");
        StepVerifier.create(service.update("root", created.getId(), request).contextWrite(all()))
                .expectErrorMatches(CustomerPersistenceTest::conflict)
                .verify();
        assertEquals("本地修改", customers.findById(created.getId()).block(WAIT).getName());
    }

    @Test
    void sourceValuesPrefillOnlyOnFirstCreationAndSavedLocalValuesSurviveSourceChanges() {
        users.createUpdate()
                .set("telephone", "19123288779")
                .set("email", "first@example.com")
                .where("id", "alice")
                .execute()
                .block(WAIT);
        var created =
                service.create("root", person("alice", "one")).contextWrite(all()).block(WAIT);
        assertEquals("来源姓名", created.getName());
        assertEquals("19123288779", created.getTelephone());
        var edit = person("alice", "one");
        edit.setVersion(0L);
        edit.setName("本地客户姓名");
        edit.setTelephone("13800000000");
        edit.setEmail("local@example.com");
        edit.setNature(null);
        service.update("root", created.getId(), edit).contextWrite(all()).block(WAIT);
        users.createUpdate()
                .set("telephone", "13900000000")
                .set("name", "来源新姓名")
                .set("email", "source@example.com")
                .where("id", "alice")
                .execute()
                .block(WAIT);
        var reused =
                service.create("root", person("alice", "two")).contextWrite(all()).block(WAIT);
        assertEquals("本地客户姓名", reused.getName());
        assertEquals("13800000000", reused.getTelephone());
        assertEquals("local@example.com", reused.getEmail());
    }

    @Test
    void lastImportErrorDoesNotWriteAnyCustomerAndProfilesMustAgreeAcrossSpaces() {
        var second = person("bob", "two");
        second.setNature("missing");
        StepVerifier.create(
                        service.importCustomers("root", List.of(person("alice", "one"), second))
                                .contextWrite(all()))
                .expectErrorSatisfies(
                        error -> assertEquals(3, ((BusinessException) error).getArgs()[0]))
                .verify();
        assertEquals(0, customers.createQuery().count().block(WAIT));
        assertEquals(0, relationships.createQuery().count().block(WAIT));
        tenantNature();
        var same = person("alice", "two");
        same.setNature("tenant");
        assertEquals(
                2,
                service.importCustomers("root", List.of(person("alice", "one"), same))
                        .contextWrite(all())
                        .block(WAIT)
                        .count());
        assertEquals(1, customers.createQuery().count().block(WAIT));
    }

    @Test
    void customerListInheritsProjectReadAndLimitsResultsToSelectedSpace() {
        service.create("root", person("alice", "one")).contextWrite(all()).block(WAIT);
        service.create("root", person("bob", "two")).contextWrite(all()).block(WAIT);
        var projectOnly = access(Set.of("root"), Set.of());
        StepVerifier.create(service.query("root", "one", new QueryParamEntity()).contextWrite(projectOnly))
                .assertNext(page -> {
                    assertEquals(1, page.getTotal());
                    assertEquals("one", page.getData().get(0).getRelationships().get(0).getSpaceId());
                }).verifyComplete();
        StepVerifier.create(service.query("root", null, new QueryParamEntity()).contextWrite(projectOnly))
                .assertNext(page -> assertEquals(2, page.getTotal())).verifyComplete();
        var foreign = new PropertySpaceEntity();
        foreign.setId("foreign");
        foreign.setRootId("other");
        foreign.setParentId("other");
        foreign.setSpaceKind("space-room");
        foreign.setName("outside");
        foreign.setFullName("other/outside");
        foreign.setLeaf(true);
        foreign.setDeleted(false);
        spaces.insert(foreign).block(WAIT);
        StepVerifier.create(service.query("root", "foreign", new QueryParamEntity()).contextWrite(projectOnly))
                .expectErrorMatches(ex -> ex instanceof org.hswebframework.web.exception.BusinessException
                        && ex.getMessage().contains("space_not_found")).verify();
        StepVerifier.create(service.export("root", "one", new QueryParamEntity()).contextWrite(projectOnly))
                .assertNext(rows -> assertEquals(1, rows.size())).verifyComplete();
        StepVerifier.create(service.boundSpaceIds("root").contextWrite(projectOnly))
                .expectNext(Set.of("one", "two")).verifyComplete();
    }

    @Test
    void projectReadIncludesProfileAndHistoryWithoutGrantingRelationshipWrites() {
        var created =
                service.create("root", person("alice", "one")).contextWrite(all()).block(WAIT);
        var record = created.getRelationships().get(0);
        var restricted = access(Set.of("two"), Set.of("alice"));
        StepVerifier.create(service.detail("root", created.getId()).contextWrite(restricted))
                .assertNext(row -> assertEquals("one", row.getRelationships().get(0).getSpaceId())).verifyComplete();
        StepVerifier.create(
                        service.deleteRelationship("root", record.getId(), 0)
                                .contextWrite(restricted))
                .expectError()
                .verify();
        StepVerifier.create(
                        service.create("root", person("alice", "two")).contextWrite(restricted))
                .expectError()
                .verify();
        assertEquals(
                1,
                service.profiles("root", new QueryParamEntity())
                        .contextWrite(restricted)
                        .block(WAIT)
                        .getTotal());
        service.deleteRelationship("root", record.getId(), 0).contextWrite(all()).block(WAIT);
        assertEquals(
                1,
                service.history("root", null, new QueryParamEntity())
                        .contextWrite(restricted)
                        .block(WAIT)
                        .getTotal());
    }

    @Test
    void duplicateConcurrentCreateHasOneWinnerAndStaleDeleteIsRejected() {
        var results =
                Flux.merge(
                                service.create("root", person("alice", "one"))
                                        .contextWrite(all())
                                        .map(v -> "ok")
                                        .onErrorReturn("conflict"),
                                service.create("root", person("alice", "one"))
                                        .contextWrite(all())
                                        .map(v -> "ok")
                                        .onErrorReturn("conflict"))
                        .collectList()
                        .block(WAIT);
        assertEquals(1, results.stream().filter("ok"::equals).count());
        var current =
                service.query("root", "one", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getData()
                        .get(0);
        var record = current.getRelationships().get(0);
        StepVerifier.create(
                        service.deleteRelationship("root", record.getId(), 9)
                                .contextWrite(all()))
                .expectErrorMatches(CustomerPersistenceTest::conflict)
                .verify();
        assertFalse(relationships.findById(record.getId()).block(WAIT).getDeleted());
        users.createUpdate().set("status", (byte) 0).where("id", "bob").execute().block(WAIT);
        StepVerifier.create(service.create("root", person("bob", "two")).contextWrite(all()))
                .expectError()
                .verify();
    }

    @Test
    void companyRejectsPersonalNatureAndCertificates() {
        var company = person("company", "one");
        company.setCustomerType("company");
        StepVerifier.create(service.create("root", company).contextWrite(all()))
                .expectError()
                .verify();
        company.setNature(null);
        company.setCertificateNumber("forbidden");
        StepVerifier.create(service.create("root", company).contextWrite(all()))
                .expectError()
                .verify();
        company.setCertificateNumber(null);
        assertEquals(
                "company",
                service.create("root", company)
                        .contextWrite(all())
                        .block(WAIT)
                        .getCustomerType());
    }

    private void tenantNature() {
        dictionary
                .createItem(
                        "customer-nature",
                        new PropertyDictionaryService.ItemRequest("tenant", "租户", true, null, null))
                .contextWrite(all())
                .block(WAIT);
    }

    private static boolean conflict(Throwable error) {
        return error instanceof BusinessException business && business.getStatus() == 409;
    }

    private static CustomerRequests.Create person(String user, String space) {
        var request = new CustomerRequests.Create();
        request.setUserId(user);
        request.setCustomerType("person");
        request.setName("补充姓名");
        request.setTelephone("123");
        request.setSpaceId(space);
        request.setNature("owner");
        return request;
    }

    private static Context all() {
        return access(Set.of("root", "one", "two"), Set.of("alice", "bob", "company"));
    }

    @SuppressWarnings("unchecked")
    private static Context access(Set<String> allowedSpaces, Set<String> allowedUsers) {
        var holder = mock(AssetsHolder.class);
        when(holder.assertPermission(anyString(), anyCollection(), any()))
                .thenAnswer(
                        call -> {
                            String type = call.getArgument(0);
                            Collection<String> ids = call.getArgument(1);
                            Set<String> allowed =
                                    "space".equals(type)
                                            ? allowedSpaces
                                            : "user".equals(type)
                                                    ? allowedUsers
                                                    : Set.of("project");
                            return ids.stream().allMatch(id -> allowed.contains(id)
                                    || ("space".equals(type) && "root".equals(id)))
                                    ? Mono.empty()
                                    : Mono.error(new AccessDenyException.NoStackTrace());
                        });
        when(holder.filter(any(Flux.class), any(), any(Function.class), any()))
                .thenAnswer(
                        call -> {
                            if ("organization".equals(call.<org.jetlinks.pro.assets.AssetType>getArgument(1).getId())) {
                                return ((Flux<PlatformOrganization>) call.getArgument(0))
                                        .filter(row -> "project".equals(row.getId()));
                            }
                            Function<Object, String> id = call.getArgument(2);
                            return ((Flux<Object>) call.getArgument(0))
                                    .filter(row -> "root".equals(id.apply(row)) || allowedSpaces.contains(id.apply(row)));
                        });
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
        ArchiveScope.class,
        PropertyDictionaryService.class,
        PropertyHouseService.class,
        PropertyCustomerService.class,
        PropertyCustomerCommandSupport.class
    })
    static class Config {
        @Bean
        SaasArchiveDictionary archiveDictionary(PropertyDictionaryService fixtures) {
            return new SaasArchiveDictionary(null) {
                @Override
                public Mono<List<Option>> items(String code) {
                    return fixtures.types().flatMap(types -> {
                        boolean enabled = types.stream().anyMatch(t -> code.equals(t.getCode()) && Boolean.TRUE.equals(t.getEnabled()));
                        return fixtures.items(code).map(items -> items.stream()
                                .map(item -> new Option(code, item.getValue(), item.getText(), enabled && Boolean.TRUE.equals(item.getEnabled())))
                                .toList());
                    });
                }
            };
        }
    }
}
