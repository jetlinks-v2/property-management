package org.jetlinks.pro.property.base.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.exception.UnAuthorizedException;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.archive.PropertyParkingOption;
import org.jetlinks.pro.property.base.web.PropertyHouseController;
import org.jetlinks.pro.property.base.service.PropertySpaceProfileService.Change;
import org.jetlinks.pro.property.base.entity.*;
import org.jetlinks.pro.property.base.command.*;
import org.jetlinks.pro.property.base.organization.OrganizationType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Signal;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;

/** 真实 PostgreSQL 验证档案事务、CAS 与资产范围，仅替换外部 AssetsHolder 授权结果。 */
@SpringBootTest(
        classes = ArchivePersistenceTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ArchivePersistenceTest {
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final Set<String> SPACE_IDS =
            Set.of("single", "tower", "middle", "room", "other");
    private static final Set<String> ORG_IDS = Set.of("project", "other-project", "untyped");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        OrganizationPersistenceTest.database(registry);
    }

    @Autowired ArchiveScope scope;
    @Autowired PropertySpaceProfileService classification;
    @Autowired ReactiveRepository<PropertySpaceProfileEntity, String> profiles;
    @Autowired PropertySpaceService spaceService;
    @Autowired PropertyOrganizationService organizationService;
    @Autowired PropertyHouseService houseService;
    @Autowired PropertyCustomerService customerService;
    @Autowired PropertyDictionaryService dictionary;
    @Autowired ReactiveRepository<PropertyOrganizationEntity, String> organizations;
    @Autowired ReactiveRepository<PropertySpaceEntity, String> spaces;
    @Autowired ReactiveRepository<PropertySpaceBindingEntity, String> bindings;
    @Autowired ReactiveRepository<PropertyHouseEntity, String> houses;
    @Autowired ReactiveRepository<PropertyCustomerEntity, String> customers;
    @Autowired ReactiveRepository<PropertyCustomerRelationshipEntity, String> relationships;
    @Autowired ReactiveRepository<PropertyDictionaryTypeEntity, String> types;
    @Autowired ReactiveRepository<PropertyDictionaryItemEntity, String> items;


    @Autowired PropertyHouseCommandSupport financeHouseCommands;
    @Autowired PropertyDictionaryCommandSupport financeDictionaryCommands;
    @Autowired PropertySpaceCommandSupport financeSpaceCommands;

    @Autowired SpaceOrganizationAssets organizationAssets;

    @Test
    void archivesAreIsolatedByRootEvenWhenBothRootsBelongToTheSameOrganization() {
        houseService.save("tower", "room", write("room", 0L, "30.00")).contextWrite(all()).block(WAIT);
        houseService.save("single", "single", write("single", 0L, "20.00")).contextWrite(all()).block(WAIT);
        customerSpace("tower-customer", "room", false, false);
        customerSpace("single-customer", "single", false, false);
        assertEquals("tower", houses.findById("room").block(WAIT).getProjectId());
        assertEquals(new BigDecimal("30.00"),
                houseService.detail("tower", "room").contextWrite(all()).block(WAIT).getBillingArea());
        assertEquals(List.of("tower-customer"), customerService.query("tower", null, new QueryParamEntity())
                .contextWrite(all()).block(WAIT).getData().stream().map(row -> row.getId()).toList());
        assertEquals(List.of("single-customer"), customerService.query("single", null, new QueryParamEntity())
                .contextWrite(all()).block(WAIT).getData().stream().map(row -> row.getId()).toList());
        StepVerifier.create(houseService.detail("tower", "single").contextWrite(all()))
                .expectErrorMatches(error -> status(error, 404)).verify(WAIT);
        StepVerifier.create(houseService.detail("project", "room").contextWrite(all()))
                .expectErrorMatches(error -> status(error, 404)).verify(WAIT);
        StepVerifier.create(houseService.detail("tower", "room")
                        .contextWrite(access(SPACE_IDS, Set.of("other-project"))))
                .expectError(AccessDenyException.class).verify(WAIT);
    }

    @Test
    void projectOptionsUseReadableOrganizationAndBoundRootPermissionsWithoutTypeMarks() {
        organizations.createUpdate()
                .setNull(PropertyOrganizationEntity::getOrganizationType)
                .where(PropertyOrganizationEntity::getId, "other-project")
                .execute().block(WAIT);
        var projects = scope.projects().contextWrite(all()).block(WAIT);
        assertEquals(Set.of("single", "tower", "other"),
                projects.stream().map(ArchiveScope.ProjectOption::id)
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals("project", projects.stream()
                .filter(project -> project.id().equals("tower"))
                .findFirst().orElseThrow().organizationId());
        assertEquals(Set.of("single", "tower"),
                scope.projects().contextWrite(access(SPACE_IDS, Set.of("project")))
                        .block(WAIT).stream().map(ArchiveScope.ProjectOption::id)
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(List.of("single"),
                scope.projects().contextWrite(access(Set.of("single"), Set.of("project")))
                        .block(WAIT).stream().map(ArchiveScope.ProjectOption::id).toList());
        assertEquals(List.of("single", "tower"),
                scope.projects("project", false).contextWrite(all())
                        .block(WAIT).stream().map(ArchiveScope.ProjectOption::id).toList());
        assertEquals(List.of("single"),
                scope.projects("project", false).contextWrite(access(Set.of("single", "other"), Set.of("project", "other-project")))
                        .block(WAIT).stream().map(ArchiveScope.ProjectOption::id).toList());
        assertEquals(List.of(),
                scope.projects("other-project", false).contextWrite(access(SPACE_IDS, Set.of("project")))
                        .block(WAIT));
    }

    @Test
    void projectOptionsIncludeAllDescendantsAndCheckOrganizationAndSpaceAccess() {
        organizations.createUpdate().set("parentId", "project").where("id", "untyped").execute().block(WAIT);
        organizations.createUpdate().set("parentId", "untyped").where("id", "other-project").execute().block(WAIT);

        assertEquals(Set.of("single", "tower", "other"),
                scope.projects("project", true).contextWrite(all())
                        .block(WAIT).stream().map(ArchiveScope.ProjectOption::id)
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(List.of("single", "tower"),
                scope.projects("project", false).contextWrite(all())
                        .block(WAIT).stream().map(ArchiveScope.ProjectOption::id).toList());
        assertEquals(List.of("other"),
                scope.projects("untyped", true).contextWrite(all())
                        .block(WAIT).stream().map(ArchiveScope.ProjectOption::id).toList());
        assertEquals(Set.of("single", "other"),
                scope.projects("project", true).contextWrite(access(Set.of("single", "other"), Set.of("project", "other-project")))
                        .block(WAIT).stream().map(ArchiveScope.ProjectOption::id)
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(List.of("single"),
                scope.projects("project", true).contextWrite(access(Set.of("single", "other"), Set.of("project", "untyped")))
                        .block(WAIT).stream().map(ArchiveScope.ProjectOption::id).toList());
        assertEquals(List.of(),
                scope.projects("untyped", true).contextWrite(access(SPACE_IDS, Set.of("other-project")))
                        .block(WAIT));
    }

    @Test
    void projectOrganizationScopeUsesBoundRootAndFiltersUnreadableDescendants() {
        organizations.createUpdate().set("parentId", "project").where("id", "untyped").execute().block(WAIT);
        organizations.createUpdate().set("parentId", "untyped").where("id", "other-project").execute().block(WAIT);
        var visible = scope.projectOrganizationIds("tower")
                .contextWrite(access(Set.of("tower"), Set.of("project", "other-project"))).block(WAIT);
        assertEquals(Set.of("project", "other-project"), Set.copyOf(visible));
        StepVerifier.create(scope.projectOrganizationIds("tower")
                        .contextWrite(access(Set.of("tower"), Set.of("other-project"))))
                .expectError(AccessDenyException.class).verify(WAIT);
    }

    @Test
    void financeTreeAndHousePageUseActiveCustomersAtAnyLevelWithoutChangingSourceLeaves() {
        for (var id : List.of("single", "middle", "room")) {
            houseService.save("single".equals(id) ? "single" : "tower", id, write(id, 0L, "30.00")).contextWrite(all()).block(WAIT);
        }
        customerSpace("parent", "middle", false, false);
        customerSpace("child", "room", false, false);
        customerSpace("ended", "single", true, false);
        customerSpace("deleted", "single", false, true);
        var tree = spaceService.customerTree("tower").contextWrite(all()).block(WAIT);
        assertEquals(List.of("tower"), tree.stream().map(PropertySpaceService.SpaceView::getId).toList());
        assertFalse(tree.get(0).getCustomerBound());
        var parent = tree.get(0).getChildren().get(0);
        assertEquals("middle", parent.getId());
        assertTrue(parent.getCustomerBound());
        assertFalse(parent.getLeaf());
        assertEquals("room", parent.getChildren().get(0).getId());
        assertTrue(parent.getChildren().get(0).getCustomerBound());

        var spacesCommand = new QueryPropertySpaceNodesCommand();
        spacesCommand.setProjectId("tower");
        spacesCommand.setCustomerBound(true);
        var nodes = financeSpaceCommands.querySpaces(spacesCommand).contextWrite(all()).block(WAIT);
        assertEquals(Set.of("tower", "middle", "room"), nodes.stream().map(node -> node.id())
                .collect(java.util.stream.Collectors.toSet()));
        assertFalse(nodes.stream().filter(node -> node.id().equals("middle")).findFirst().orElseThrow().leaf());

        var query = new QueryPropertyHousesCommand();
        query.setProjectId("tower");
        query.setCustomerBound(true);
        query.setPageSize(1);
        var first = financeHouseCommands.queryHouses(query).contextWrite(all()).block(WAIT);
        query.setPageIndex(1);
        var second = financeHouseCommands.queryHouses(query).contextWrite(all()).block(WAIT);
        assertEquals(2, first.total());
        assertEquals(2, second.total());
        assertEquals(Set.of("middle", "room"), Set.of(first.data().get(0).spaceId(), second.data().get(0).spaceId()));

        var limited = spaceService.customerTree("tower")
                .contextWrite(access(Set.of("tower", "room"), Set.of("project"))).block(WAIT);
        assertEquals(List.of("room"), limited.stream().map(PropertySpaceService.SpaceView::getId).toList());
        StepVerifier.create(spaceService.customerTree("tower")).expectError().verify(WAIT);
        assertEquals(1, spaceService.tree("tower").contextWrite(all()).block(WAIT).size());

        relationships.createUpdate().set("endTime", 2000L).where("id", "parent").execute().block(WAIT);
        var refreshed = spaceService.customerTree("tower").contextWrite(all()).block(WAIT);
        assertFalse(refreshed.get(0).getChildren().get(0).getCustomerBound());
        assertEquals("room", refreshed.get(0).getChildren().get(0).getChildren().get(0).getId());
        customers.createUpdate().set("deleted", true).where("id", "child").execute().block(WAIT);
        assertTrue(spaceService.customerTree("tower").contextWrite(all()).block(WAIT).isEmpty());
        assertEquals(0, financeHouseCommands.queryHouses(query).contextWrite(all()).block(WAIT).total());
    }

    private void customerSpace(String id, String space, boolean ended, boolean deleted) {
        var customer = new PropertyCustomerEntity();
        customer.setId(id);
        customer.setProjectId("single".equals(space) ? "single" : "tower");
        customer.setUserId(id);
        customer.setCustomerType("person");
        customer.setName("测试客户");
        customer.setTelephone("13000000000");
        customer.setDeleted(deleted);
        customer.setVersion(0L);
        customers.insert(customer).block(WAIT);
        var relation = new PropertyCustomerRelationshipEntity();
        relation.setId(id);
        relation.setProjectId("single".equals(space) ? "single" : "tower");
        relation.setCustomerId(id);
        relation.setSpaceId(space);
        relation.setStartTime(1000L);
        relation.setEndTime(ended ? 2000L : null);
        relation.setDeleted(false);
        relation.setVersion(0L);
        relationships.insert(relation).block(WAIT);
    }

    @Test
    void overviewMatchesAllVisibleLevelsAndRejectsMixedProjectScope() {
        houseService
                .save("single", "single", write("single", 0L, "123.45"))
                .contextWrite(all())
                .block(WAIT);
        houseService.save("tower", "middle", write("middle", 0L, "30.00"))
                .contextWrite(all()).block(WAIT);
        var command = new QueryPropertyHouseSummaryCommand();
        command.setProjectIds(List.of("single", "tower", "tower"));
        var result =
                financeHouseCommands.queryHouseSummary(command).contextWrite(all()).block(WAIT);
        assertEquals(4, result.houseCount());
        assertEquals(2, result.incompleteCount());
        assertEquals("153.45", result.billingArea());
        assertEquals(4, result.states().stream().mapToLong(s -> s.count()).sum());
        var list = Flux.fromIterable(List.of("single", "tower"))
                .concatMap(id -> houseService.query(id, null, new QueryParamEntity()))
                .flatMapIterable(page -> page.getData()).contextWrite(all()).collectList().block(WAIT);
        assertEquals(list.size(), result.houseCount());
        assertEquals(list.stream().filter(row -> !row.getCompleted()).count(), result.incompleteCount());
        houseService.delete("tower", "middle", 1L).contextWrite(all()).block(WAIT);
        var deleted = financeHouseCommands.queryHouseSummary(command).contextWrite(all()).block(WAIT);
        assertEquals(4, deleted.houseCount());
        assertEquals(3, deleted.incompleteCount());
        assertEquals("123.45", deleted.billingArea());
        command.setProjectIds(List.of("tower"));
        var limited =
                financeHouseCommands
                        .queryHouseSummary(command)
                        .contextWrite(access(Set.of("tower", "room"), Set.of("project")))
                        .block(WAIT);
        assertEquals(2, limited.houseCount());
        assertEquals(2, limited.incompleteCount());
        assertEquals("0.00", limited.billingArea());
        command.setProjectIds(List.of("single", "other"));
        StepVerifier.create(
                        financeHouseCommands
                                .queryHouseSummary(command)
                                .contextWrite(access(SPACE_IDS, Set.of("project"))))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        command.setProjectIds(List.of());
        StepVerifier.create(financeHouseCommands.queryHouseSummary(command).contextWrite(all()))
                .expectErrorMatches(error -> status(error, 400))
                .verify(WAIT);
    }


    @Test
    void failedOrganizationAssetRegistrationRollsBackBusinessBinding() {
        when(organizationAssets.change(eq("single"), eq("project"), isNull()))
                .thenReturn(Mono.error(new BusinessException.NoStackTrace("资产登记失败", 503)));
        try {
            StepVerifier.create(spaceService.bind("single", null, 0).contextWrite(all()))
                    .expectErrorMatches(error -> status(error, 503)).verify(WAIT);
            var retained = bindings.findById("single").block(WAIT);
            assertEquals("project", retained.getOrganizationId());
            assertEquals(0L, retained.getVersion());
        } finally {
            when(organizationAssets.change(eq("single"), eq("project"), isNull()))
                    .thenReturn(Mono.empty());
        }
    }

    @Test
    void parkingOptionsUseVisibleDirectParentsAndOnlyCompletedParkingLeaves() {
        var snapshot = SpaceSnapshot.from(List.of(
                SpaceSnapshotTest.node("tower", null, "时代都会"),
                SpaceSnapshotTest.node("group", "tower", "A组团"),
                SpaceSnapshotTest.node("garage", "group", "地下车库"),
                SpaceSnapshotTest.node("a1", "garage", "A001"),
                SpaceSnapshotTest.node("a2", "garage", "A002"),
                SpaceSnapshotTest.node("a3", "garage", "A003"),
                SpaceSnapshotTest.node("a4", "garage", "A004")));
        spaces.insertBatch(snapshot.values().stream().filter(n -> !"tower".equals(n.getId())).toList()).block(WAIT);
        var ids = new HashSet<>(SPACE_IDS);
        ids.addAll(snapshot.keySet());
        var allowed = access(ids, ORG_IDS);
        for (String type : List.of("parking", "garage")) {
            dictionary.createItem("house-type", item(type, true, null)).contextWrite(allowed).block(WAIT);
        }
        Map.of("room", "parking", "garage", "garage", "a1", "parking", "a2", "parking", "a3", "garage")
                .forEach((id, type) -> houseService.save("tower", id, new PropertyHouseService.HouseWrite(
                        0L, type, "delivered", BigDecimal.TEN, null, null, null, null, id))
                        .contextWrite(allowed).block(WAIT));

        var http = new PropertyHouseController(houseService, null, null);
        var command = new QueryPropertyParkingOptionsCommand();
        command.setProjectId("tower");
        var garages = http.garages("tower").contextWrite(allowed).block(WAIT);
        assertEquals(List.of("garage", "middle"), garages.stream().map(PropertyParkingOption::id).sorted().toList());
        assertEquals(garages, financeHouseCommands.queryParkingOptions(command).contextWrite(allowed).block(WAIT));
        command.setGarageId("garage");
        var slots = http.parkingSlots("tower", "garage").contextWrite(allowed).block(WAIT);
        assertEquals(List.of(new PropertyParkingOption("a1", "A001", "时代都会/A组团/地下车库/A001"),
                new PropertyParkingOption("a2", "A002", "时代都会/A组团/地下车库/A002")), slots);
        assertEquals(slots, financeHouseCommands.queryParkingOptions(command).contextWrite(allowed).block(WAIT));
        assertEquals(List.of(), http.parkingSlots("tower", "group").contextWrite(allowed).block(WAIT));
        var limited = access(Set.of("tower", "garage", "a2"), ORG_IDS);
        assertEquals(List.of(slots.get(1)), http.parkingSlots("tower", "garage").contextWrite(limited).block(WAIT));
        var noGarage = access(Set.of("tower", "a1"), ORG_IDS);
        assertEquals(List.of(), http.garages("tower").contextWrite(noGarage).block(WAIT));
        StepVerifier.create(financeHouseCommands.queryParkingOptions(command).contextWrite(noGarage))
                .expectError(AccessDenyException.class).verify(WAIT);
        StepVerifier.create(http.parkingSlots("single", "garage").contextWrite(allowed))
                .expectErrorMatches(e -> status(e, 404)).verify(WAIT);
        StepVerifier.create(http.garages("tower").contextWrite(access(ids, Set.of("other-project"))))
                .expectError(AccessDenyException.class).verify(WAIT);
        houseService.delete("tower", "a2", 1L).contextWrite(allowed).block(WAIT);
        assertEquals(List.of(), http.garages("tower").contextWrite(limited).block(WAIT));
    }

    @Test
    void financeCommandsReadOnlyCompletedHousesAndKeepExistingDirectorySeparate() {
        houseService.save("single", "single", write("single", 0L, "123.45"))
                .contextWrite(all()).block(WAIT);
        var request = new QueryPropertyHousesCommand();
        request.setProjectId("single");
        var page = financeHouseCommands.queryHouses(request).contextWrite(all()).block(WAIT);
        assertEquals(1, page.total());
        assertEquals("single", page.data().get(0).spaceId());
        assertEquals(new BigDecimal("123.45"), page.data().get(0).billingArea());
        request.setPageSize(201);
        StepVerifier.create(financeHouseCommands.queryHouses(request).contextWrite(all()))
                .expectErrorMatches(e -> status(e, 400)).verify(WAIT);
        var spaceRequest = new QueryPropertySpaceNodesCommand();
        spaceRequest.setProjectId("single");
        var nodes = financeSpaceCommands.querySpaces(spaceRequest).contextWrite(all()).block(WAIT);
        assertEquals(Set.of("single"),
                nodes.stream().map(n -> n.id()).collect(java.util.stream.Collectors.toSet()));
        assertEquals("propertyService:directory", QueryPropertySpacesCommand.SERVICE_ID);
    }

    @Test
    void financeContextProviderOpensItsOwnTransactionAndRejectsIncompleteOrUnreadableHouse() {
        var request = new QueryPropertyHouseContextCommand();
        request.setProjectId("single"); request.setSpaceId("single"); request.setForUpdate(true);
        StepVerifier.create(financeHouseCommands.queryHouseContext(request).contextWrite(all()))
                .expectErrorMatches(e -> status(e, 409)).verify(WAIT);
        houseService.save("single", "single", write("single", 0L, "30.00"))
                .contextWrite(all()).block(WAIT);
        // No caller transaction: the separately deployed provider owns the read transaction.
        var restored = new QueryPropertyHouseContextCommand();
        request.readable().forEach(restored::with);
        var commandSupport = org.jetlinks.supports.command.JavaBeanCommandSupport.create(financeHouseCommands);
        var context = commandSupport.execute(restored).contextWrite(all()).block(WAIT);
        assertEquals("single", context.house().spaceId());
        assertTrue(context.customers().isEmpty());
        StepVerifier.create(financeHouseCommands.queryHouseContext(request)
                .contextWrite(access(Set.of("room"), ORG_IDS)))
                .expectError().verify(WAIT);
    }

    @Test
    void financeDictionaryCommandFiltersDisabledOptionsAndRejectsDisabledCategory() {
        var request = new QueryPropertyDictionaryOptionsCommand(); request.setTypeCode("house-type");
        dictionary.createItem("house-type", item("closed", false, null)).contextWrite(all()).block(WAIT);
        var options = financeDictionaryCommands.queryOptions(request).contextWrite(all()).block(WAIT);
        assertEquals(List.of("residential"), options.stream().map(n -> n.value()).toList());
        var type = dictionary.types().contextWrite(all()).block(WAIT).stream()
                .filter(n -> "house-type".equals(n.getCode())).findFirst().orElseThrow();
        dictionary.updateType(type.getId(), type("house-type", false, type.getVersion()))
                .contextWrite(all()).block(WAIT);
        StepVerifier.create(financeDictionaryCommands.queryOptions(request).contextWrite(all()))
                .expectErrorMatches(e -> status(e, 409)).verify(WAIT);
        StepVerifier.create(financeDictionaryCommands.queryOptions(request)).expectError().verify(WAIT);
    }

    @BeforeEach
    void prepare() {
        profiles.deleteById(profiles.createQuery().fetch().map(PropertySpaceProfileEntity::getId)).block(WAIT);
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
        houses.deleteById(houses.createQuery().fetch().map(PropertyHouseEntity::getId)).block(WAIT);
        bindings.deleteById(bindings.createQuery().fetch().map(PropertySpaceBindingEntity::getId))
                .block(WAIT);
        spaces.deleteById(spaces.createQuery().fetch().map(PropertySpaceEntity::getId)).block(WAIT);
        organizations
                .deleteById(
                        organizations.createQuery().fetch().map(PropertyOrganizationEntity::getId))
                .block(WAIT);
        items.deleteById(items.createQuery().fetch().map(PropertyDictionaryItemEntity::getId))
                .block(WAIT);
        types.deleteById(types.createQuery().fetch().map(PropertyDictionaryTypeEntity::getId))
                .block(WAIT);
        organization("project", OrganizationType.project);
        organization("other-project", OrganizationType.project);
        organization("untyped", null);
        var snapshot =
                SpaceSnapshot.from(
                        List.of(
                                SpaceSnapshotTest.node("single", null, "仅一栋"),
                                SpaceSnapshotTest.node("tower", null, "多层根"),
                                SpaceSnapshotTest.node("middle", "tower", "任意中间层"),
                                SpaceSnapshotTest.node("room", "middle", "末端"),
                                SpaceSnapshotTest.node("other", null, "其他项目")));
        spaces.insertBatch(new ArrayList<>(snapshot.values())).block(WAIT);
        binding("single", "project");
        binding("tower", "project");
        binding("other", "other-project");
        dictionary.createType(type("house-type", true, null)).contextWrite(all()).block(WAIT);
        dictionary.createType(type("house-state", true, null)).contextWrite(all()).block(WAIT);
        dictionary
                .createItem("house-type", item("residential", true, null))
                .contextWrite(all())
                .block(WAIT);
        dictionary
                .createItem("house-state", item("delivered", true, null))
                .contextWrite(all())
                .block(WAIT);
    }

    @Test
    void typedSpaceInformationUsesRealAncestorsBeforeSubtreeCropping() {
        spaces.createUpdate()
                .set("spaceTypeId", "building-type")
                .set("spaceTypeName", "楼栋")
                .where("id", "single")
                .execute()
                .block(WAIT);
        spaces.createUpdate()
                .set("spaceTypeId", "project-type")
                .set("spaceTypeName", "项目")
                .where("id", "tower")
                .execute()
                .block(WAIT);
        spaces.createUpdate()
                .set("spaceTypeId", "custom-type")
                .set("spaceTypeName", "自定义层级")
                .where("id", "middle")
                .execute()
                .block(WAIT);
        spaces.createUpdate()
                .set("spaceTypeId", "room-type")
                .set("spaceTypeName", "房间号")
                .set("name", "末端/含斜线")
                .where("id", "room")
                .execute()
                .block(WAIT);
        var single = houseService.detail("single", "single").contextWrite(all()).block(WAIT);
        assertEquals(
                List.of(
                        new PropertySpaceEntity.SpaceSegment(
                                "single", "仅一栋", "building-type", "楼栋")),
                single.getSpaceSegments());
        var leaf =
                houseService
                        .query("tower", "room", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getData()
                        .get(0);
        assertEquals(
                List.of("tower", "middle", "room"),
                leaf.getSpaceSegments().stream()
                        .map(PropertySpaceEntity.SpaceSegment::id)
                        .toList());
        assertEquals(
                List.of("项目", "自定义层级", "房间号"),
                leaf.getSpaceSegments().stream()
                        .map(PropertySpaceEntity.SpaceSegment::typeName)
                        .toList());
        assertEquals("末端/含斜线", leaf.getSpaceSegments().get(2).name());
    }

    @Test
    void dictionaryCommandRequiresAuthenticationAndReturnsOnlyEnabledPublicValues() {
        var provider = new PropertyDictionaryItemsCommandSupport(dictionary);
        var request = new org.jetlinks.pro.property.base.command.QueryPropertyDictionaryItemsCommand(); request.setTypeCode("house-type");
        StepVerifier.create(provider.query(request)).expectError(UnAuthorizedException.class).verify(WAIT);
        var result = provider.query(request).contextWrite(all()).collectList().block(WAIT);
        assertEquals(1, result.size()); assertEquals("residential", result.get(0).value());
        var itemId = PropertyDictionaryService.identity("house-type", "residential");
        dictionary.updateItem(itemId, item("residential", false, 0L)).contextWrite(all()).block(WAIT);
        assertTrue(provider.query(request).contextWrite(all()).collectList().block(WAIT).isEmpty());
        dictionary.updateItem(itemId, item("residential", true, 1L)).contextWrite(all()).block(WAIT);
        dictionary.updateType(PropertyDictionaryService.identity("type", "house-type"), type("house-type", false, 0L)).contextWrite(all()).block(WAIT);
        assertTrue(provider.query(request).contextWrite(all()).collectList().block(WAIT).isEmpty());
        request.setTypeCode("missing-type"); assertTrue(provider.query(request).contextWrite(all()).collectList().block(WAIT).isEmpty());
    }
    @Test
    void everyAuthorizedLevelCanBeCompletedAndSubtreeIncludesCurrentNode() {
        var initial =
                houseService
                        .query("tower", null, new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT);
        assertEquals(3, initial.getTotal());
        assertEquals(
                Set.of("tower", "middle", "room"),
                initial.getData().stream()
                        .map(PropertyHouseService.HouseView::getId)
                        .collect(java.util.stream.Collectors.toSet()));
        assertTrue(
                initial.getData().stream().noneMatch(PropertyHouseService.HouseView::getCompleted));
        assertTrue(
                houseService
                        .save("single", "single", write("single", 0L, "10.25"))
                        .contextWrite(all())
                        .block(WAIT)
                        .getCompleted());
        assertTrue(
                houseService
                        .save("tower", "room", write("room", 0L, "20"))
                        .contextWrite(all())
                        .block(WAIT)
                        .getCompleted());
        assertTrue(houseService.save("tower", "middle", write("middle", 0L, "30"))
                .contextWrite(all()).block(WAIT).getCompleted());
        var subtree = houseService.query("tower", "middle", new QueryParamEntity())
                .contextWrite(all()).block(WAIT);
        assertEquals(Set.of("middle", "room"), subtree.getData().stream()
                .map(PropertyHouseService.HouseView::getId).collect(java.util.stream.Collectors.toSet()));
        assertEquals("middle", houseService.requireCompleted("tower", "middle", CrudAssetPermission.save)
                .contextWrite(all()).block(WAIT).getId());
        StepVerifier.create(houseService.requireCompleted("tower", "tower", CrudAssetPermission.save)
                .contextWrite(all())).expectErrorMatches(error -> status(error, 409)).verify(WAIT);
        assertFalse(spaces.findById("middle").block(WAIT).getLeaf());
        assertEquals(3, houses.createQuery().count().block(WAIT));
    }

    @Test
    void permissionFilteredTreeNeverTurnsIntermediateNodeIntoLeafAndProjectScopeCannotBeCrossed() {
        var limited = access(Set.of("tower", "middle"), Set.of("project"));
        var tree = spaceService.tree("tower").contextWrite(limited).block(WAIT);
        assertEquals(1, tree.size());
        assertEquals("tower", tree.get(0).getId());
        var middle = tree.get(0).getChildren().get(0);
        assertEquals("middle", middle.getId());
        assertTrue(middle.getChildren().isEmpty());
        assertFalse(middle.getLeaf());
        assertEquals(
                2,
                houseService
                        .query("tower", null, new QueryParamEntity())
                        .contextWrite(limited)
                        .block(WAIT)
                        .getTotal());
        StepVerifier.create(houseService.detail("tower", "room").contextWrite(limited))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        StepVerifier.create(houseService.detail("tower", "other").contextWrite(all()))
                .expectErrorMatches(error -> status(error, 404))
                .verify(WAIT);
        StepVerifier.create(
                        scope.project("other")
                                .contextWrite(limited))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        StepVerifier.create(spaceService.tree("tower"))
                .expectError(UnAuthorizedException.class)
                .verify(WAIT);
        assertEquals(List.of("tower"), scope.projects().contextWrite(limited).block(WAIT)
                .stream().map(ArchiveScope.ProjectOption::id).toList());
        assertEquals(1, spaceService.roots().contextWrite(limited).block(WAIT).size());
    }

    @Test
    void bindingRequiresAssetVisibilityWithoutGeneralSavePermission() {
        bindings.deleteById(List.of("single", "tower", "other")).block(WAIT);
        var projectReader = access(Set.of("single"), Set.of("project"), Set.of(CrudAssetPermission.read));
        var otherProjectReader = access(Set.of("single"), Set.of("other-project"), Set.of(CrudAssetPermission.read));

        StepVerifier.create(spaceService.bind("single", "other-project", 0).contextWrite(projectReader))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        StepVerifier.create(spaceService.bind("tower", "project", 0).contextWrite(projectReader))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        assertEquals("project",
                spaceService.bind("single", "project", 0).contextWrite(projectReader).block(WAIT)
                        .getOrganizationId());
        StepVerifier.create(spaceService.bind("single", "other-project", 1).contextWrite(otherProjectReader))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        StepVerifier.create(spaceService.bind("single", null, 1).contextWrite(otherProjectReader))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        assertEquals("project", bindings.findById("single").block(WAIT).getOrganizationId());
        assertNull(spaceService.bind("single", null, 1).contextWrite(projectReader).block(WAIT)
                .getOrganizationId());
    }

    @Test
    void rootBindingUsesCasRejectsInvalidOrganizationAndChecksBothAssetBoundaries() {
        // 此测试验证单根 CAS；移除其他测试为多种房屋层级准备的旧关联。
        bindings.deleteById("tower").block(WAIT);
        bindings.deleteById("other").block(WAIT);
        StepVerifier.create(spaceService.bind("middle", "project", 0).contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
        StepVerifier.create(
                        spaceService
                                .bind("single", "missing", 0)
                                .contextWrite(access(SPACE_IDS, Set.of("project", "missing"))))
                .expectErrorMatches(error -> status(error, 404))
                .verify(WAIT);
        StepVerifier.create(
                        spaceService
                                .bind("single", "other-project", 0)
                                .contextWrite(access(SPACE_IDS, Set.of("project"))))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        StepVerifier.create(
                        spaceService
                                .bind("single", null, 0)
                                .contextWrite(access(Set.of("room"), ORG_IDS)))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        var signals =
                Flux.merge(
                                spaceService.bind("single", "project", 0).materialize(),
                                spaceService.bind("single", "other-project", 0).materialize())
                        .contextWrite(all())
                        .collectList()
                        .block(WAIT);
        oneWinner(signals);
        var persisted = bindings.findById("single").block(WAIT);
        assertEquals(1L, persisted.getVersion());
        var root =
                spaceService.roots().contextWrite(all()).block(WAIT).stream()
                        .filter(row -> row.getId().equals("single"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(persisted.getOrganizationId(), root.getOrganizationId());
        assertEquals(1L, root.getVersion());
        spaceService.bind("single", null, 1).contextWrite(all()).block(WAIT);
        assertNull(bindings.findById("single").block(WAIT).getOrganizationId());
        assertEquals(2L, bindings.findById("single").block(WAIT).getVersion());
    }

    @Test
    void boundOrganizationTypeCannotChangeOrClearUntilSpaceIsUnbound() {
        bindings.deleteById("tower").block(WAIT);
        for (OrganizationType type : new OrganizationType[] {OrganizationType.external, null}) {
            StepVerifier.create(organizationService.updateType("project", type, 0).contextWrite(all()))
                    .expectErrorMatches(error -> status(error, 409)
                            && "error.property_archive_organization_in_use".equals(error.getMessage()))
                    .verify(WAIT);
        }
        var unchanged = organizations.findById("project").block(WAIT);
        assertEquals(OrganizationType.project, unchanged.getOrganizationType());
        assertEquals(0L, unchanged.getVersion());
        spaceService.bind("single", null, 0).contextWrite(all()).block(WAIT);
        var changed = organizationService.updateType("project", OrganizationType.external, 0)
                .contextWrite(all()).block(WAIT);
        assertEquals(OrganizationType.external, changed.getOrganizationType());
        var cleared = organizationService.updateType("project", null, changed.getVersion())
                .contextWrite(all()).block(WAIT);
        assertNull(cleared.getOrganizationType());
    }

    @Test
    void onlyOneRootCanBindToAnOrganizationAcrossBothEndpoints() {
        bindings.deleteById("single").block(WAIT);
        bindings.deleteById("tower").block(WAIT);
        var signals = Flux.merge(
                        spaceService.bind("single", "untyped", 0).materialize(),
                        spaceService.bindAll("untyped", List.of(new PropertySpaceService.RootBinding("tower", 0)))
                                .map(views -> views.get(0)).materialize())
                .contextWrite(all()).collectList().block(WAIT);
        oneWinner(signals);
        assertEquals(1, bindings.createQuery().where("organizationId", "untyped").count().block(WAIT));
        var winner = signals.stream().filter(Signal::isOnNext).findFirst().orElseThrow().get();
        var available = winner.getId().equals("single") ? "tower" : "single";
        StepVerifier.create(spaceService.bind(available, "untyped", 0).contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409)
                        && "error.property_archive_organization_already_bound".equals(error.getMessage()))
                .verify(WAIT);
        spaceService.bind(winner.getId(), null, winner.getVersion()).contextWrite(all()).block(WAIT);
        assertEquals("untyped", spaceService.bind(available, "untyped", 0).contextWrite(all()).block(WAIT)
                .getOrganizationId());
    }

    @Test
    void existingBindingEndpointAcceptsOneUnassignedRoot() {
        bindings.deleteById("tower").block(WAIT);
        var free = new PropertySpaceService.RootBinding("tower", 0);
        var occupied = new PropertySpaceService.RootBinding("single", 0);
        StepVerifier.create(spaceService.bindAll("untyped", List.of(free, occupied)).contextWrite(all()))
                .expectErrorMatches(error -> status(error, 400)).verify(WAIT);
        StepVerifier.create(spaceService.bindAll("untyped", List.of(occupied)).contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409)
                        && "error.property_archive_root_already_bound".equals(error.getMessage()))
                .verify(WAIT);
        StepVerifier.create(spaceService.bindAll("untyped", List.of(free))
                        .contextWrite(access(Set.of("single"), Set.of("untyped"))))
                .expectError(AccessDenyException.class).verify(WAIT);
        assertNull(bindings.findById("tower").block(WAIT));
        assertEquals("project", bindings.findById("single").block(WAIT).getOrganizationId());

        var linked = spaceService.bindAll("untyped", List.of(free)).contextWrite(all()).block(WAIT);
        assertEquals(List.of("tower"), linked.stream().map(PropertySpaceService.SpaceView::getId).toList());
    }

    @Test
    void rootPreviewChecksOrganizationAndSpacePermissionsAndPreservesSourceLeaf() {
        var tree = spaceService.rootTree("tower").contextWrite(all()).block(WAIT);
        assertEquals("tower", tree.get(0).getId());
        assertEquals("room", tree.get(0).getChildren().get(0).getChildren().get(0).getId());
        var limited = access(Set.of("tower", "middle"), Set.of("project"));
        var middle =
                spaceService
                        .rootTree("tower")
                        .contextWrite(limited)
                        .block(WAIT)
                        .get(0)
                        .getChildren()
                        .get(0);
        assertTrue(middle.getChildren().isEmpty());
        assertFalse(middle.getLeaf());
        StepVerifier.create(
                        spaceService
                                .rootTree("tower")
                                .contextWrite(access(Set.of("middle"), Set.of("project"))))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        StepVerifier.create(
                        spaceService
                                .rootTree("tower")
                                .contextWrite(access(SPACE_IDS, Set.of("other-project"))))
                .expectError(AccessDenyException.class)
                .verify(WAIT);
        StepVerifier.create(spaceService.rootTree("middle").contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
        StepVerifier.create(spaceService.rootTree("tower"))
                .expectError(UnAuthorizedException.class)
                .verify(WAIT);
    }

    @Test
    void concurrentDictionaryCodesAndValuesHaveOneWinnerButDifferentTypesMayReuseValues() {
        oneWinner(
                Flux.merge(
                                dictionary.createType(type("custom", true, null)).materialize(),
                                dictionary.createType(type("custom", true, null)).materialize())
                        .contextWrite(all())
                        .collectList()
                        .block(WAIT));
        oneWinner(
                Flux.merge(
                                dictionary
                                        .createItem("custom", item("same", true, null))
                                        .materialize(),
                                dictionary
                                        .createItem("custom", item("same", true, null))
                                        .materialize())
                        .contextWrite(all())
                        .collectList()
                        .block(WAIT));
        dictionary.createType(type("another", true, null)).contextWrite(all()).block(WAIT);
        var independent =
                dictionary
                        .createItem("another", item("same", true, null))
                        .contextWrite(all())
                        .block(WAIT);
        assertEquals("same", independent.getValue());
        assertEquals("another", independent.getTypeCode());
        assertEquals(2, items.createQuery().where("value", "same").count().block(WAIT));
    }

    @Test
    void dictionaryIdentityIsImmutableAndDisabledSelectionsOnlyRetainExistingValue() {
        var kind =
                types.findById(PropertyDictionaryService.identity("type", "house-type"))
                        .block(WAIT);
        var residential =
                items.findById(PropertyDictionaryService.identity("house-type", "residential"))
                        .block(WAIT);
        StepVerifier.create(
                        dictionary
                                .updateType(kind.getId(), type("renamed-code", true, 0L))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 400))
                .verify(WAIT);
        StepVerifier.create(
                        dictionary
                                .updateItem(residential.getId(), item("changed", true, 0L))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 400))
                .verify(WAIT);
        StepVerifier.create(
                        dictionary
                                .updateItem(
                                        residential.getId(),
                                        new PropertyDictionaryService.ItemRequest(
                                                "residential", "住宅", true, 0L, "house-state"))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 400))
                .verify(WAIT);
        houseService
                .save("single", "single", write("single", 0L, "10"))
                .contextWrite(all())
                .block(WAIT);
        dictionary
                .updateItem(residential.getId(), item("residential", false, 0L))
                .contextWrite(all())
                .block(WAIT);
        StepVerifier.create(
                        houseService
                                .save("tower", "room", write("room", 0L, "20"))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
        assertEquals(
                2L,
                houseService
                        .save("single", "single", write("single", 1L, "11"))
                        .contextWrite(all())
                        .block(WAIT)
                        .getVersion());
        assertFalse(
                dictionary.items("house-type").contextWrite(all()).block(WAIT).get(0).getEnabled());
        dictionary
                .updateItem(residential.getId(), item("residential", true, 1L))
                .contextWrite(all())
                .block(WAIT);
        dictionary.updateType(kind.getId(), type(null, false, 0L)).contextWrite(all()).block(WAIT);
        StepVerifier.create(
                        houseService
                                .save("tower", "room", write("room", 0L, "20"))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
        assertEquals(
                3L,
                houseService
                        .save("single", "single", write("single", 2L, "12"))
                        .contextWrite(all())
                        .block(WAIT)
                        .getVersion());
        assertEquals("house-type", types.findById(kind.getId()).block(WAIT).getCode());
    }

    @Test
    void billingAreaValidationAndSameVersionConcurrentUpdateProtectPersistedHouse() {
        var invalid =
                new ArrayList<BigDecimal>(
                        Arrays.asList(
                                null,
                                BigDecimal.ZERO,
                                new BigDecimal("-1"),
                                new BigDecimal("0.001"),
                                new BigDecimal("10000000000000000")));
        for (var area : invalid) {
            var input =
                    new PropertyHouseService.HouseWrite(
                            0L, "residential", "delivered", area, null, null, null, null, "single");
            StepVerifier.create(houseService.save("single", "single", input).contextWrite(all()))
                    .expectErrorMatches(error -> status(error, 400))
                    .verify(WAIT);
        }
        assertEquals(0, houses.createQuery().count().block(WAIT));
        houseService
                .save("single", "single", write("single", 0L, "10.00"))
                .contextWrite(all())
                .block(WAIT);
        oneWinner(
                Flux.merge(
                                houseService
                                        .save("single", "single", write("single", 1L, "21.25"))
                                        .materialize(),
                                houseService
                                        .save("single", "single", write("single", 1L, "31.50"))
                                        .materialize())
                        .contextWrite(all())
                        .collectList()
                        .block(WAIT));
        var saved = houses.findById("single").block(WAIT);
        assertEquals(2L, saved.getVersion());
        assertTrue(
                Set.of(new BigDecimal("21.25"), new BigDecimal("31.50"))
                        .contains(saved.getBillingArea()));
        assertEquals("tester", saved.getModifierId());
    }

    @Test
    void houseImportIsAtomicAndCannotOverwriteCompletedRows() {
        StepVerifier.create(
                        houseService
                                .importRows(
                                        "tower",
                                        List.of(
                                                write("room", 0L, "10"),
                                                write("middle", 0L, "-1")))
                                .contextWrite(all()))
                .expectError()
                .verify(WAIT);
        assertEquals(0, houses.createQuery().count().block(WAIT));
        assertEquals(
                2,
                houseService
                        .importRows(
                                "tower",
                                List.of(write("room", 0L, "10"), write("middle", 0L, "20")))
                        .contextWrite(all())
                        .block(WAIT)
                        .count());
        StepVerifier.create(
                        houseService
                                .importRows("tower", List.of(write("room", 1L, "999")))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
        assertEquals(
                0,
                new BigDecimal("10")
                        .compareTo(houses.findById("room").block(WAIT).getBillingArea()));
        assertEquals(1L, houses.findById("room").block(WAIT).getVersion());
    }

    @Test
    void clearedHouseHidesBusinessFieldsInDetailListAndExportAndCanBeCompletedAgain() {
        var input =
                new PropertyHouseService.HouseWrite(
                        0L,
                        "residential",
                        "delivered",
                        new BigDecimal("100"),
                        new BigDecimal("110"),
                        new BigDecimal("90"),
                        1000L,
                        "原备注",
                        "single");
        houseService.save("single", "single", input).contextWrite(all()).block(WAIT);
        houseService.delete("single", "single", 1).contextWrite(all()).block(WAIT);

        var detail = houseService.detail("single", "single").contextWrite(all()).block(WAIT);
        var listed =
                houseService
                        .query("single", "single", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .getData()
                        .get(0);
        var exported =
                houseService
                        .export("single", "single", new QueryParamEntity())
                        .contextWrite(all())
                        .block(WAIT)
                        .get(0);
        for (var view : List.of(detail, listed, exported)) {
            assertFalse(view.getCompleted());
            assertEquals("single", view.getSpaceId());
            assertEquals("仅一栋", view.getName());
            assertNotNull(view.getFullName());
            assertEquals(2L, view.getVersion());
            assertNull(view.getHouseType());
            assertNull(view.getHouseState());
            assertNull(view.getBillingArea());
            assertNull(view.getBuildingArea());
            assertNull(view.getInsideArea());
            assertNull(view.getDeliveryDate());
            assertNull(view.getRemark());
        }
        // 逻辑删除保留原始资料；重新完善仍使用删除后的版本，拒绝旧页面覆盖。
        var deleted = houses.findById("single").block(WAIT);
        assertTrue(deleted.getDeleted());
        assertEquals("原备注", deleted.getRemark());
        StepVerifier.create(
                        houseService
                                .save("single", "single", write("single", 1L, "80"))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
        var saved =
                houseService
                        .save("single", "single", write("single", detail.getVersion(), "80"))
                        .contextWrite(all())
                        .block(WAIT);
        assertTrue(saved.getCompleted());
        assertEquals(3L, saved.getVersion());
        assertEquals(0, new BigDecimal("80").compareTo(saved.getBillingArea()));
        assertNull(saved.getRemark());
    }

    @Test
    void activeCustomerPreventsDeleteThenSoftDeletePreservesSourceAndBindingCannotMoveUsedRoot() {
        houseService
                .save("single", "single", write("single", 0L, "10"))
                .contextWrite(all())
                .block(WAIT);
        var relation = new PropertyCustomerRelationshipEntity();
        relation.setId("active");
        relation.setProjectId("single");
        relation.setCustomerId("customer");
        relation.setSpaceId("single");
        relation.setStartTime(1000L);
        relation.setDeleted(false);
        relation.setVersion(0L);
        relationships.insert(relation).block(WAIT);
        StepVerifier.create(houseService.delete("single", "single", 1).contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
        assertFalse(houses.findById("single").block(WAIT).getDeleted());
        relationships
                .createUpdate()
                .set("endTime", 2000L)
                .where("id", "active")
                .execute()
                .block(WAIT);
        houseService.delete("single", "single", 1).contextWrite(all()).block(WAIT);
        assertTrue(houses.findById("single").block(WAIT).getDeleted());
        assertFalse(spaces.findById("single").block(WAIT).getDeleted());
        assertFalse(
                houseService
                        .detail("single", "single")
                        .contextWrite(all())
                        .block(WAIT)
                        .getCompleted());
        assertEquals(2L, houses.findById("single").block(WAIT).getVersion());
        StepVerifier.create(spaceService.bind("single", "other-project", 0).contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
        assertEquals("project", bindings.findById("single").block(WAIT).getOrganizationId());
    }

    @Test
    void dictionarySortDescriptionAndNullClearingArePersistedForTypesAndItems() {
        var first =
                dictionary
                        .createType(
                                new PropertyDictionaryService.TypeRequest(
                                        "z-sort", "前分类", true, null, -1L, "分类说明"))
                        .contextWrite(all())
                        .block(WAIT);
        dictionary
                .createType(
                        new PropertyDictionaryService.TypeRequest(
                                "a-sort", "后分类", true, null, 5L, null))
                .contextWrite(all())
                .block(WAIT);
        dictionary
                .createType(
                        new PropertyDictionaryService.TypeRequest(
                                "b-sort", "同序分类", true, null, 5L, null))
                .contextWrite(all())
                .block(WAIT);
        dictionary
                .createType(
                        new PropertyDictionaryService.TypeRequest(
                                "null-sort", "空序分类", true, null, null, null))
                .contextWrite(all())
                .block(WAIT);
        var ordered = dictionary.types().contextWrite(all()).block(WAIT);
        assertEquals("z-sort", ordered.get(0).getCode());
        assertEquals("null-sort", ordered.get(ordered.size() - 1).getCode());
        assertTrue(
                ordered.indexOf(
                                ordered.stream()
                                        .filter(t -> t.getCode().equals("a-sort"))
                                        .findFirst()
                                        .orElseThrow())
                        < ordered.indexOf(
                                ordered.stream()
                                        .filter(t -> t.getCode().equals("b-sort"))
                                        .findFirst()
                                        .orElseThrow()));
        assertEquals("分类说明", types.findById(first.getId()).block(WAIT).getDescription());
        var changed =
                dictionary
                        .updateType(
                                first.getId(),
                                new PropertyDictionaryService.TypeRequest(
                                        null, "更新名称", false, 0L, null, null))
                        .contextWrite(all())
                        .block(WAIT);
        assertNull(changed.getSortIndex());
        assertNull(changed.getDescription());
        assertEquals(1L, changed.getVersion());
        for (String value : List.of("b", "a")) {
            dictionary
                    .createItem(
                            "a-sort",
                            new PropertyDictionaryService.ItemRequest(
                                    value, value, true, null, null, 1L, "说明" + value))
                    .contextWrite(all())
                    .block(WAIT);
        }
        var last =
                dictionary
                        .createItem(
                                "a-sort",
                                new PropertyDictionaryService.ItemRequest(
                                        "c", "末位", true, null, null, null, "待清除"))
                        .contextWrite(all())
                        .block(WAIT);
        assertEquals(
                List.of("a", "b", "c"),
                dictionary.items("a-sort").contextWrite(all()).block(WAIT).stream()
                        .map(PropertyDictionaryItemEntity::getValue)
                        .toList());
        var item =
                dictionary
                        .updateItem(
                                last.getId(),
                                new PropertyDictionaryService.ItemRequest(
                                        null, "最前", true, 0L, null, -2L, null))
                        .contextWrite(all())
                        .block(WAIT);
        assertEquals(-2L, item.getSortIndex());
        assertNull(item.getDescription());
        assertEquals(
                "c", dictionary.items("a-sort").contextWrite(all()).block(WAIT).get(0).getValue());
        StepVerifier.create(
                        dictionary
                                .updateType(
                                        first.getId(),
                                        new PropertyDictionaryService.TypeRequest(
                                                null, "说明超长", true, 1L, 0L, "x".repeat(513)))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 400))
                .verify(WAIT);
        StepVerifier.create(
                        dictionary
                                .updateItem(
                                        item.getId(),
                                        new PropertyDictionaryService.ItemRequest(
                                                null, "说明超长", true, 1L, null, 0L, "x".repeat(513)))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 400))
                .verify(WAIT);
        assertEquals(
                0L,
                new PropertyDictionaryService.TypeRequest("old", "旧构造", true, null).sortIndex());
        assertEquals(
                0L,
                new PropertyDictionaryService.ItemRequest("old", "旧构造", true, null, null)
                        .sortIndex());
    }

    @Test
    void boundTypesCannotBeDeletedAndCustomTypeRequiresItsItemsToBeDeletedFirst() {
        dictionary.createType(type("customer-nature", true, null)).contextWrite(all()).block(WAIT);
        dictionary.createType(type("certificate-type", true, null)).contextWrite(all()).block(WAIT);
        for (String code :
                List.of("house-type", "house-state", "customer-nature", "certificate-type")) {
            String id = PropertyDictionaryService.identity("type", code);
            StepVerifier.create(dictionary.deleteType(id, 0).contextWrite(all()))
                    .expectErrorMatches(error -> status(error, 409))
                    .verify(WAIT);
            assertFalse(types.findById(id).block(WAIT).getDeleted());
            assertEquals(0L, types.findById(id).block(WAIT).getVersion());
        }
        var custom =
                dictionary
                        .createType(type("custom-delete", true, null))
                        .contextWrite(all())
                        .block(WAIT);
        var option =
                dictionary
                        .createItem("custom-delete", item("keep-code", false, null))
                        .contextWrite(all())
                        .block(WAIT);
        StepVerifier.create(dictionary.deleteType(custom.getId(), 0).contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
        dictionary.deleteItem(option.getId(), 0).contextWrite(all()).block(WAIT);
        assertTrue(items.findById(option.getId()).block(WAIT).getDeleted());
        assertTrue(dictionary.items("custom-delete").contextWrite(all()).block(WAIT).isEmpty());
        StepVerifier.create(
                        dictionary
                                .createItem("custom-delete", item("keep-code", true, null))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
        dictionary.deleteType(custom.getId(), 0).contextWrite(all()).block(WAIT);
        assertTrue(types.findById(custom.getId()).block(WAIT).getDeleted());
        assertTrue(
                dictionary.types().contextWrite(all()).block(WAIT).stream()
                        .noneMatch(t -> t.getId().equals(custom.getId())));
        StepVerifier.create(
                        dictionary
                                .createType(type("custom-delete", true, null))
                                .contextWrite(all()))
                .expectErrorMatches(error -> status(error, 409))
                .verify(WAIT);
    }

    @Test
    void referencedItemsCannotBeDeletedEvenWhenTheirBusinessRowsAreHistoricalOrSoftDeleted() {
        houseService
                .save("single", "single", write("single", 0L, "10"))
                .contextWrite(all())
                .block(WAIT);
        houseService.delete("single", "single", 1).contextWrite(all()).block(WAIT);
        dictionary.createType(type("certificate-type", true, null)).contextWrite(all()).block(WAIT);
        dictionary.createType(type("customer-nature", true, null)).contextWrite(all()).block(WAIT);
        dictionary
                .createItem("certificate-type", item("passport", true, null))
                .contextWrite(all())
                .block(WAIT);
        dictionary
                .createItem("customer-nature", item("owner", true, null))
                .contextWrite(all())
                .block(WAIT);
        var customer = new PropertyCustomerEntity();
        customer.setId("deleted-customer");
        customer.setProjectId("single");
        customer.setUserId("historical-user");
        customer.setCustomerType("person");
        customer.setName("历史客户");
        customer.setTelephone("123");
        customer.setCertificateType("passport");
        customer.setVersion(0L);
        customer.setDeleted(true);
        customers.insert(customer).block(WAIT);
        var relation = new PropertyCustomerRelationshipEntity();
        relation.setId("ended-deleted");
        relation.setProjectId("single");
        relation.setCustomerId(customer.getId());
        relation.setSpaceId("single");
        relation.setNature("owner");
        relation.setStartTime(1000L);
        relation.setEndTime(2000L);
        relation.setVersion(0L);
        relation.setDeleted(true);
        relationships.insert(relation).block(WAIT);
        var references =
                Map.of(
                        "house-type",
                        "residential",
                        "house-state",
                        "delivered",
                        "certificate-type",
                        "passport",
                        "customer-nature",
                        "owner");
        for (var reference : references.entrySet()) {
            String id =
                    PropertyDictionaryService.identity(reference.getKey(), reference.getValue());
            StepVerifier.create(dictionary.deleteItem(id, 0).contextWrite(all()))
                    .expectErrorMatches(error -> status(error, 409))
                    .verify(WAIT);
            assertFalse(items.findById(id).block(WAIT).getDeleted());
            dictionary
                    .updateItem(id, item(reference.getValue(), false, 0L))
                    .contextWrite(all())
                    .block(WAIT);
            var resolved = dictionary.items(reference.getKey()).contextWrite(all()).block(WAIT);
            assertTrue(
                    resolved.stream()
                            .anyMatch(
                                    i ->
                                            i.getValue().equals(reference.getValue())
                                                    && !i.getEnabled()));
        }
        assertTrue(customers.findById(customer.getId()).block(WAIT).getDeleted());
        assertTrue(relationships.findById(relation.getId()).block(WAIT).getDeleted());
        assertTrue(houses.findById("single").block(WAIT).getDeleted());
    }

    private static PropertyHouseService.HouseWrite write(String space, Long version, String area) {
        return new PropertyHouseService.HouseWrite(
                version,
                "residential",
                "delivered",
                new BigDecimal(area),
                null,
                null,
                null,
                null,
                space);
    }

    private static PropertyDictionaryService.TypeRequest type(
            String code, boolean enabled, Long version) {
        return new PropertyDictionaryService.TypeRequest(code, "字典分类", enabled, version);
    }

    private static PropertyDictionaryService.ItemRequest item(
            String value, boolean enabled, Long version) {
        return new PropertyDictionaryService.ItemRequest(value, "选项", enabled, version, null);
    }

    private void organization(String id, OrganizationType kind) {
        var row = new PropertyOrganizationEntity();
        row.setId(id);
        row.setName(id);
        row.setOrganizationType(kind);
        row.setVersion(0L);
        row.setDeleted(false);
        organizations.insert(row).block(WAIT);
    }

    private void binding(String root, String project) {
        var row = new PropertySpaceBindingEntity();
        row.setId(root);
        row.setOrganizationId(project);
        row.setVersion(0L);
        row.setDeleted(false);
        bindings.insert(row).block(WAIT);
    }

    private static boolean status(Throwable error, int status) {
        return error instanceof BusinessException business && business.getStatus() == status;
    }

    private static void oneWinner(List<? extends Signal<?>> signals) {
        assertEquals(1, signals.stream().filter(Signal::isOnNext).count());
        assertEquals(
                1, signals.stream().filter(signal -> status(signal.getThrowable(), 409)).count());
    }

    @Test
    void profilesKeepHouseDataAndCheckSourceVersionProjectAndRoot() {
        houseService.save("tower", "room", write("room", 0L, "30.00")).contextWrite(all()).block(WAIT);
        var floor = new Change("middle", "garageFloor", -1, 0L, null);
        var slot = new Change("room", "parkingSpace", null, 0L, null);
        classification.save("tower", List.of(floor, slot)).contextWrite(all()).block(WAIT);
        var result = classification.list("tower").contextWrite(all()).block(WAIT);
        assertEquals(11, result.options().size());
        assertTrue(result.nodes().stream().anyMatch(row -> row.spaceId().equals("tower")
                && row.spaceType().equals("community") && !row.writable()));
        assertEquals(-1, profiles.findById("middle").block(WAIT).getFloorNumber());
        assertEquals(1L, profiles.findById("room").block(WAIT).getVersion());
        assertEquals("residential", houses.findById("room").block(WAIT).getHouseType());
        var update = new Change("middle", "building", null, 1L, null);
        assertThrows(BusinessException.class, () -> classification.save("tower", List.of(update, slot))
                .contextWrite(all()).block(WAIT));
        assertEquals(-1, profiles.findById("middle").block(WAIT).getFloorNumber());
        classification.save("tower", List.of(update)).contextWrite(all()).block(WAIT);
        assertNull(profiles.findById("middle").block(WAIT).getFloorNumber());
        spaces.createUpdate().set("sourceUpdateTime", 22L).set("name", "新名称")
                .where("id", "middle").execute().block(WAIT);
        assertThrows(BusinessException.class, () -> classification.save("tower",
                List.of(new Change("middle", "", null, 2L, null))).contextWrite(all()).block(WAIT));
        assertEquals("building", profiles.findById("middle").block(WAIT).getSpaceType());
        spaces.createUpdate().set("rootId", "other").set("parentId", "other")
                .where("id", "room").execute().block(WAIT);
        var moved = classification.list("other").contextWrite(all()).block(WAIT).nodes().stream()
                .filter(row -> row.spaceId().equals("room")).findFirst().orElseThrow();
        assertNull(moved.spaceType());
        assertEquals(0L, moved.version());
        classification.save("other", List.of(slot)).contextWrite(all()).block(WAIT);
        assertEquals("other", profiles.findById("room").block(WAIT).getProjectId());
    }

    @Test
    void competingProfileUpdatesCannotOverwriteAnotherEditorsChanges() {
        var save = classification.save("tower", List.of(new Change("middle", "floor", 2, 0L, null)))
                .contextWrite(all());
        var results = Flux.merge(save.materialize(), save.materialize()).collectList().block(WAIT);
        assertEquals(1, results.stream().filter(Signal::isOnComplete).count());
        assertEquals(1, results.stream().filter(result -> result.getThrowable() instanceof BusinessException).count());
        assertEquals(1L, profiles.findById("middle").block(WAIT).getVersion());
    }

    @Test
    void classificationRejectsInvalidOrUnauthorizedBatchesAndProtectsDictionaryReferences() {
        var building = new Change("middle", "building", null, 0L, null);
        for (var invalid : List.of(
                building, new Change("tower", "other", null, 0L, null),
                new Change("room", "community", null, 0L, null),
                new Change("room", "room", 1, 0L, null),
                new Change("room", "floor", 0, 0L, null),
                new Change("room", "garageFloor", null, 0L, null),
                new Change("room", "unknown", null, 0L, null))) {
            assertThrows(BusinessException.class, () -> classification.save("tower", List.of(building, invalid))
                    .contextWrite(all()).block(WAIT));
        }
        assertThrows(AccessDenyException.class, () -> classification.save("tower", List.of(building))
                .contextWrite(access(SPACE_IDS, ORG_IDS, Set.of(CrudAssetPermission.read))).block(WAIT));
        assertThrows(AccessDenyException.class, () -> classification.save("tower",
                List.of(building, new Change("room", "room", null, 0L, null)))
                .contextWrite(access(Set.of("tower", "middle"), ORG_IDS)).block(WAIT));
        assertEquals(0, profiles.createQuery().count().block(WAIT));
        var code = PropertySpaceProfileService.DICTIONARY;
        dictionary.createType(type(code, true, null)).contextWrite(all()).block(WAIT);
        var item = dictionary.createItem(code, item("building", true, null)).contextWrite(all()).block(WAIT);
        dictionary.createItem(code, item("room", false, null)).contextWrite(all()).block(WAIT);
        assertThrows(BusinessException.class, () -> classification.save("tower",
                List.of(new Change("room", "room", null, 0L, null))).contextWrite(all()).block(WAIT));
        classification.save("tower", List.of(building)).contextWrite(all()).block(WAIT);
        classification.save("tower", List.of(new Change("middle", "", null, 1L, null)))
                .contextWrite(all()).block(WAIT);
        assertTrue(profiles.findById("middle").block(WAIT).getDeleted());
        assertThrows(BusinessException.class, () -> dictionary.deleteItem(item.getId(), item.getVersion())
                .contextWrite(all()).block(WAIT));
    }

    private static Context all() {
        return access(SPACE_IDS, ORG_IDS);
    }

    private static Context access(Set<String> allowedSpaces, Set<String> allowedOrganizations) {
        return access(allowedSpaces, allowedOrganizations, EnumSet.allOf(CrudAssetPermission.class));
    }

    @SuppressWarnings("unchecked")
    private static Context access(Set<String> allowedSpaces, Set<String> allowedOrganizations,
                                  Set<CrudAssetPermission> permissions) {
        var holder = mock(AssetsHolder.class);
        // 集合重载通过 assertPermission0 进行一次批量鉴权，单节点走字符串重载。
        when(holder.assertPermission0(eq(ArchiveScope.SPACE), anyCollection(), any()))
                .thenAnswer(call -> allowedSpaces.containsAll(call.<Collection<String>>getArgument(1))
                        && permissions.contains(call.getArgument(2))
                        ? Mono.empty() : Mono.error(new AccessDenyException.NoStackTrace()));
        when(holder.assertPermission(anyString(), anyCollection(), any()))
                .thenAnswer(
                        call -> {
                            String type = call.getArgument(0);
                            Collection<String> ids = call.getArgument(1);
                            Set<String> allowed =
                                    "space".equals(type)
                                            ? allowedSpaces
                                            : "organization".equals(type)
                                                    ? allowedOrganizations
                                                    : Set.of();
                            return allowed.containsAll(ids) && permissions.contains(call.getArgument(2))
                                    ? Mono.empty()
                                    : Mono.error(new AccessDenyException.NoStackTrace());
                        });
        when(holder.filter(any(Flux.class), any(), any(Function.class), any()))
                .thenAnswer(
                        call -> {
                            Function<Object, String> id = call.getArgument(2);
                            return ((Flux<Object>) call.getArgument(0))
                                    .filter(
                                            row ->
                                                    (row instanceof PropertyOrganizationEntity
                                                                    ? allowedOrganizations
                                                                    : allowedSpaces)
                                                            .contains(id.apply(row)));
                        });
        var user = new SimpleUser();
        user.setId("tester");
        user.setUsername("测试人员");
        var auth = new SimpleAuthentication();
        auth.setUser(user);
        return Context.of(AssetsHolder.class, holder, Authentication.class, auth);
    }

    @Import({CustomerPersistenceTest.Config.class, PropertySpaceService.class, PropertyHouseCommandSupport.class, PropertyDictionaryCommandSupport.class, PropertySpaceCommandSupport.class, PropertySpaceProfileService.class})
    static class Config {
        @org.springframework.context.annotation.Bean
        SpaceOrganizationAssets organizationAssets() {
            var assets = org.mockito.Mockito.mock(SpaceOrganizationAssets.class);
            org.mockito.Mockito.when(assets.change(org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.nullable(String.class), org.mockito.ArgumentMatchers.nullable(String.class)))
                    .thenReturn(reactor.core.publisher.Mono.empty());
            return assets;
        }
    }
}
