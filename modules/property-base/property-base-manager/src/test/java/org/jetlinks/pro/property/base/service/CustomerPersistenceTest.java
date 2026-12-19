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
    @Autowired SaasUserSource platform;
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
        reset(platform);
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
    void occupancyDateIsRequiredForBothCustomerTypes() {
        var link = new CustomerRequests.Link();
        link.setSpaceId("one");
        link.setNature("owner");
        org.junit.jupiter.api.Assertions.assertThrows(org.hswebframework.web.exception.BusinessException.class,
                () -> PropertyCustomerService.validateLink("person", link));
        link.setNature(null);
        link.setMoveInDate(" ");
        org.junit.jupiter.api.Assertions.assertThrows(org.hswebframework.web.exception.BusinessException.class,
                () -> PropertyCustomerService.validateLink("company", link));
        link.setMoveInDate("2026-02-28");
        PropertyCustomerService.validateLink("company", link);
    }

    @Test
    void pcRegistersCoOwnersWithSeparateRolesAndKeepsHistory() {
        var first = person(null, "one");
        first.setPrimaryContact(true);
        first.setEmergencyPhone("123456");
        first.setOwnerVerification("unbound");
        first.setPlateNumbers("渝A12345,渝B12345");
        var account = new CustomerRequests.Account();
        account.setUsername("customer-test");
        account.setPassword(UUID.randomUUID().toString());
        first.setAccount(account);
        when(platform.createCustomerAccount(any())).thenReturn(Mono.just("new-user"));
        var owner = service.register("root", first).contextWrite(all()).block(WAIT);
        assertEquals("new-user", owner.getUserId());
        assertEquals("customer-test", owner.getAccountName());
        assertEquals("123456", owner.getEmergencyPhone());
        assertEquals("unbound", owner.getOwnerVerification());
        assertEquals("渝A12345,渝B12345", owner.getPlateNumbers());
        var second = person(null, "one");
        second.setPrimaryContact(true);
        StepVerifier.create(service.register("root", second).contextWrite(all()))
                .expectErrorMatches(CustomerPersistenceTest::conflict).verify(WAIT);
        second.setPrimaryContact(false);
        second.setPrimaryPayer(true);
        var other = service.register("root", second).contextWrite(all()).block(WAIT);
        assertNull(other.getUserId());
        assertEquals(2, service.query("root", "one", new QueryParamEntity()).contextWrite(all()).block(WAIT).getTotal());
        var link = owner.getRelationships().get(0);
        service.deleteRelationship("root", link.getId(), link.getVersion()).contextWrite(all()).block(WAIT);
        assertTrue(service.history("root", "one", new QueryParamEntity()).contextWrite(all())
                .block(WAIT).getData().get(0).getPrimaryContact());
        assertTrue(service.detail("root", other.getId()).contextWrite(all())
                .block(WAIT).getRelationships().get(0).getPrimaryPayer());
        assertEquals("new-user", customers.findById(owner.getId()).block(WAIT).getUserId());
    }

    @Test
    void failedAccountCreationRollsBackHouseAndCustomer() {
        var request = person(null, "one");
        var account = new CustomerRequests.Account();
        account.setUsername("test-user");
        account.setPassword(UUID.randomUUID().toString());
        request.setAccount(account);
        when(platform.createCustomerAccount(any())).thenReturn(Mono.error(new IllegalStateException()));
        StepVerifier.create(service.register("root", request).contextWrite(all()))
                .expectError(IllegalStateException.class).verify(WAIT);
        assertEquals(0, customers.createQuery().count().block(WAIT));
        assertEquals(0, relationships.createQuery().count().block(WAIT));
    }

    @Test
    void identityCardRequiresNumberAndParkingMustBelongToTheChosenArea() {
        var request = person(null, "one");
        request.setCertificateType("id-card");
        request.setCertificateNumber("   ");
        StepVerifier.create(service.register("root", request).contextWrite(all()))
                .expectErrorMatches(error -> "error.property_customer_certificate_required".equals(error.getMessage()))
                .verify(WAIT);
        request.setCertificateType(null);
        request.setCertificateNumber(null);
        for (String[] item : List.of(
                new String[]{"a", "root", "space-parking-area"},
                new String[]{"b", "root", "space-parking-area"},
                new String[]{"floor", "a", "floor"},
                new String[]{"a01", "floor", "space-parking-space"})) {
            var node = new PropertySpaceEntity();
            node.setId(item[0]);
            node.setParentId(item[1]);
            node.setSpaceKind(item[2]);
            node.setRootId("root");
            node.setName(item[0]);
            node.setFullName("root/" + item[0]);
            node.setLeaf("a01".equals(item[0]));
            node.setDeleted(false);
            spaces.insert(node).block(WAIT);
        }
        request.setParkingAreaId("b");
        request.setParkingSpaceId("a01");
        StepVerifier.create(service.register("root", request).contextWrite(all()))
                .expectErrorMatches(error -> "error.property_customer_parking_invalid".equals(error.getMessage()))
                .verify(WAIT);
        request.setParkingAreaId("a");
        var saved = service.register("root", request).contextWrite(all()).block(WAIT);
        assertEquals("a / a01", saved.getParkingNumbers());
        assertEquals("a01", saved.getParkingSpaceId());
        var edit = new CustomerRequests.Profile();
        edit.setName(saved.getName());
        edit.setTelephone(saved.getTelephone());
        edit.setVersion(saved.getVersion());
        var cleared = service.update("root", saved.getId(), edit).contextWrite(all()).block(WAIT);
        assertNull(cleared.getParkingNumbers());
        assertNull(cleared.getParkingSpaceId());
        assertNull(cleared.getParkingAreaId());
    }

    @Test
    void completedParkingAndCommonAreasAreNotCustomerRooms() {
        for (String kind : List.of("space-parking-space", "space-common-area", "space-site")) {
            spaces.createUpdate().set("spaceKind", kind).where("id", "one").execute().block(WAIT);
            StepVerifier.create(service.register("root", person(null, "one")).contextWrite(all()))
                    .expectErrorMatches(error -> error instanceof BusinessException e
                            && e.getMessage().equals("error.property_customer_room_required"))
                    .verify(WAIT);
        }
        assertEquals(0, customers.createQuery().count().block(WAIT));
    }

    @Test
    void companyCanOpenAccountLaterUsingContactAndKeepTheSameRoom() {
        var request = person(null, "two");
        request.setCustomerType("company");
        request.setNature(null);
        request.setName("测试企业");
        var company = service.register("root", request).contextWrite(all()).block(WAIT);
        assertNull(company.getUserId());
        var link = company.getRelationships().get(0);
        request.setVersion(company.getVersion());
        request.setRelationshipId(link.getId());
        request.setRelationshipVersion(link.getVersion());
        request.setContactName("测试经办人");
        request.setContactMobile("13800000000");
        request.setPrimaryPayer(true);
        request.setLeaseNumber("lease-1");
        var account = new CustomerRequests.Account();
        account.setUsername("company-test");
        account.setPassword(UUID.randomUUID().toString());
        request.setAccount(account);
        when(platform.createCustomerAccount(any())).thenAnswer(call -> {
            var user = call.<org.jetlinks.sdk.server.auth.UserSaveRequest.User>getArgument(0);
            assertEquals("测试经办人", user.getName());
            assertEquals("13800000000", user.getTelephone());
            return Mono.just("company-user");
        });
        var saved = service.update("root", company.getId(), request).contextWrite(all()).block(WAIT);
        assertEquals("company-user", saved.getUserId());
        assertEquals(link.getId(), saved.getRelationships().get(0).getId());
        assertTrue(saved.getRelationships().get(0).getPrimaryPayer());
        assertEquals("lease-1", saved.getRelationships().get(0).getLeaseNumber());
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
        request.setMoveInDate("2026-01-01");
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
        request.setMoveInDate("2026-02-03");
        request.setFaceFileIds("photo1");
        request.setDocumentFileIds("doc1,doc2");
        service.update("root", created.getId(), request).contextWrite(all()).block(WAIT);
        var links = service.detail("root", created.getId()).contextWrite(all()).block(WAIT).getRelationships();
        var edited = links.stream().filter(link -> "one".equals(link.getSpaceId())).findFirst().orElseThrow();
        assertEquals("photo1", edited.getFaceFileIds());
        assertEquals("doc1,doc2", edited.getDocumentFileIds());
        assertNull(links.stream().filter(link -> "two".equals(link.getSpaceId())).findFirst().orElseThrow().getDocumentFileIds());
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
        var first = person(null, "one");
        var second = person(null, "two");
        second.setNature("missing");
        StepVerifier.create(
                        service.importCustomers("root", List.of(first, second))
                                .contextWrite(all()))
                .expectErrorSatisfies(
                        error -> assertEquals(3, ((BusinessException) error).getArgs()[0]))
                .verify();
        assertEquals(0, customers.createQuery().count().block(WAIT));
        assertEquals(0, relationships.createQuery().count().block(WAIT));
        tenantNature();
        var same = person(null, "two");
        same.setNature("tenant");
        assertEquals(
                2,
                service.importCustomers("root", List.of(first, same))
                        .contextWrite(all())
                        .block(WAIT)
                        .count());
        assertEquals(1, customers.createQuery().count().block(WAIT));
        StepVerifier.create(service.importCustomers("root", List.of(first)).contextWrite(all()))
                .expectError(BusinessException.class).verify();
        assertEquals(2, relationships.createQuery().count().block(WAIT));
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
    void customerActionsInheritProjectScopeAndKeepEndedRelationships() {
        var restricted = access(Set.of("root"), Set.of("alice"));
        var created =
                service.create("root", person("alice", "one")).contextWrite(restricted).block(WAIT);
        var record = created.getRelationships().get(0);
        StepVerifier.create(service.detail("root", created.getId()).contextWrite(restricted))
                .assertNext(row -> assertEquals("one", row.getRelationships().get(0).getSpaceId())).verifyComplete();
        StepVerifier.create(
                        service.deleteRelationship("root", record.getId(), 0)
                                .contextWrite(restricted))
                .verifyComplete();
        StepVerifier.create(service.create("root", person("alice", "two")).contextWrite(restricted))
                .assertNext(row -> assertEquals("two", row.getRelationships().get(0).getSpaceId()))
                .verifyComplete();
        assertEquals(
                1,
                service.profiles("root", new QueryParamEntity())
                        .contextWrite(restricted)
                        .block(WAIT)
                        .getTotal());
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

    @Test
    void newImportOpensOneAccountForTwoRoomsAndRejectsDuplicateLoginsBeforeWriting() {
        var one = person(null, "one");
        var two = person(null, "two");
        var account = new CustomerRequests.Account();
        account.setUsername("test-owner");
        account.setPassword(UUID.randomUUID().toString());
        one.setAccount(account);
        two.setAccount(account);
        when(platform.customerAccount("test-owner")).thenReturn(Mono.just(Optional.empty()));
        when(platform.createCustomerAccount(any())).thenReturn(Mono.just("user-new"));
        two.setName("其他客户");
        StepVerifier.create(service.importCustomers("root", List.of(one, two)).contextWrite(all()))
                .expectError(BusinessException.class).verify(WAIT);
        verify(platform, never()).createCustomerAccount(any());
        two.setName(one.getName());
        var result = service.importCustomers("root", List.of(one, two)).contextWrite(all()).block(WAIT);
        assertEquals(1, result.createdAccounts());
        assertEquals(2, result.count());
        verify(platform).createCustomerAccount(any());
        assertEquals("user-new", customers.createQuery().fetch().single().block(WAIT).getUserId());
    }

    @Test
    void linkExistingChecksPhoneAndAccessAndNeverCreatesUser() {
        var one = person(null, "one");
        var account = new CustomerRequests.Account();
        account.setExisting(true);
        account.setUsername("alice");
        one.setAccount(account);
        var match = new org.jetlinks.sdk.server.auth.UserDetail();
        match.setId("alice");
        match.setUsername("alice");
        match.setStatus((byte) 1);
        match.setTelephone("wrong");
        when(platform.customerAccount("alice")).thenReturn(Mono.just(Optional.of(match)));
        StepVerifier.create(service.register("root", one).contextWrite(all()))
                .expectError(BusinessException.class).verify(WAIT);
        match.setTelephone(one.getTelephone());
        StepVerifier.create(service.register("root", one).contextWrite(access(Set.of("root","one"), Set.of())))
                .expectError(AccessDenyException.class).verify(WAIT);
        var result = service.register("root", one).contextWrite(all()).block(WAIT);
        assertEquals("alice", result.getUserId());
        assertEquals("alice", result.getAccountName());
        verify(platform, never()).createCustomerAccount(any());
    }

    private static CustomerRequests.Create person(String user, String space) {
        var request = new CustomerRequests.Create();
        request.setUserId(user);
        request.setCustomerType("person");
        request.setName("补充姓名");
        request.setTelephone("123");
        request.setSpaceId(space);
        request.setMoveInDate("2026-01-01");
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
        SaasUserSource platform() {
            return mock(SaasUserSource.class);
        }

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
