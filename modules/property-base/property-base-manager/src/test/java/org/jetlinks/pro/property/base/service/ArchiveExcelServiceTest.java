package org.jetlinks.pro.property.base.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.entity.*;
import org.jetlinks.pro.property.base.excel.ArchiveExcel;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.multipart.FilePart;

import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.*;

class ArchiveExcelServiceTest {
    final ArchiveScope scope = mock(ArchiveScope.class);
    final PropertyHouseService houses = mock(PropertyHouseService.class);
    final PropertyCustomerService customers = mock(PropertyCustomerService.class);
    final PropertyUserService users = mock(PropertyUserService.class);
    final SaasArchiveDictionary dictionary = mock(SaasArchiveDictionary.class);
    final ArchiveExcelService service =
            new ArchiveExcelService(scope, houses, customers, users, dictionary);

    @Test
    void archiveIncludesRoomsParkingAndCommonAreasBeforePagingAndExport() {
        var floor = new PropertySpaceEntity();
        floor.setId("floor");
        floor.setSpaceKind("space-floor");
        var room = new PropertySpaceEntity();
        room.setId("101");
        room.setSpaceKind("space-room");
        var parking = new PropertySpaceEntity();
        parking.setId("A001");
        parking.setSpaceKind("space-parking-space");
        var common = new PropertySpaceEntity();
        common.setId("hall");
        common.setSpaceKind("space-common-area");
        var site = new PropertySpaceEntity();
        site.setId("lawn");
        site.setSpaceKind("space-site");
        var pending = new PropertySpaceEntity();
        pending.setId("102");
        pending.setSpaceKind("space-room");
        when(scope.spaces("project", "floor", CrudAssetPermission.read))
                .thenReturn(Mono.just(List.of(floor, room, parking, pending, common, site)));
        when(scope.spaces("project", "A001", CrudAssetPermission.read))
                .thenReturn(Mono.just(List.of(parking)));
        var completed = new PropertyHouseEntity();
        completed.setId("101");
        completed.setProjectId("project");
        completed.setVersion(1L);
        org.hswebframework.ezorm.rdb.mapping.ReactiveRepository<PropertyHouseEntity, String> repo =
                mock(org.hswebframework.ezorm.rdb.mapping.ReactiveRepository.class);
        org.hswebframework.ezorm.rdb.mapping.ReactiveQuery<PropertyHouseEntity> records =
                mock(org.hswebframework.ezorm.rdb.mapping.ReactiveQuery.class, RETURNS_SELF);
        when(repo.createQuery()).thenReturn(records);
        when(records.fetch()).thenReturn(reactor.core.publisher.Flux.just(completed));
        var domain = new PropertyHouseService(scope, dictionary, repo, null);
        var query = new org.hswebframework.web.api.crud.entity.QueryParamEntity();
        query.setPageSize(1);
        query.setPageIndex(1);
        var page = domain.queryArchive("project", "floor", query).block();
        assertEquals(5, page.getTotal());
        assertEquals("A001", page.getData().get(0).getSpaceId());
        query.setPageIndex(0);
        var slot = domain.queryArchive("project", "A001", query).block().getData().get(0);
        assertEquals("space-parking-space", slot.getSpaceKind());
        assertFalse(slot.isRoom());
        query.and("completed", "eq", false);
        assertEquals(List.of("A001", "102", "hall", "lawn"), domain.exportArchive("project", "floor", query).block().stream()
                .map(PropertyHouseService.HouseView::getSpaceId).toList());
        assertEquals(6, domain.query("project", "floor",
                new org.hswebframework.web.api.crud.entity.QueryParamEntity()).block().getTotal());
    }

    @Test
    void templateSeparatesPendingPathsAndRejectsExamples() {
        when(scope.archiveName("project", CrudAssetPermission.read)).thenReturn(Mono.just("5G园区"));
        var room = ArchiveImportMatcherTest.house("101", "园区/101");
        room.setRoom(true);
        room.setCompleted(false);
        var done = ArchiveImportMatcherTest.house("102", "园区/102");
        done.setRoom(true);
        done.setCompleted(true);
        var parking = ArchiveImportMatcherTest.house("P", "园区/A001");
        parking.setSpaceKind("space-parking-space");
        parking.setCompleted(false);
        var common = ArchiveImportMatcherTest.house("C", "园区/草坪");
        common.setSpaceKind("space-site");
        common.setCompleted(false);
        var garage = ArchiveImportMatcherTest.house("garage", "园区/车场");
        garage.setSpaceKind("space-parking-area");
        when(houses.export(eq("project"), isNull(), any()))
                .thenReturn(Mono.just(List.of(done, room, parking, common, garage)));
        when(dictionary.items(anyString())).thenReturn(Mono.just(List.of()));
        var document = service.template("project", "house").block();
        assertEquals(List.of("园区/101"), document.options().get("房间"));
        assertEquals(List.of("园区/草坪"), document.options().get("公区"));
        assertEquals(List.of("园区/A001"), document.options().get("车位"));
        var file = mock(FilePart.class);
        when(file.filename()).thenReturn("rooms.xlsx");
        when(file.content()).thenReturn(ArchiveExcel.write(document));
        StepVerifier.create(service.importHouses("project", file))
                .expectErrorMatches(e -> "error.property_excel_example".equals(e.getMessage())).verify();
        verify(houses, never()).importRows(anyString(), anyList());
    }

    @Test
    void customerTemplatesLeaveEntrySheetBlankAndKeepOneSeparateExample() {
        when(scope.archiveName("project", CrudAssetPermission.save)).thenReturn(Mono.just("5G园区"));
        var first = new PropertyHouseService.HouseView();
        first.setCompleted(true);
        first.setFullName("5G园区/101");
        var second = new PropertyHouseService.HouseView();
        second.setCompleted(true);
        second.setFullName("5G园区/102");
        when(houses.export(eq("project"), isNull(), any()))
                .thenReturn(Mono.just(List.of(first, second)));
        when(dictionary.items(anyString())).thenReturn(Mono.just(List.of()));
        when(users.customerReferences()).thenReturn(Mono.just(List.of()));
        for (String type : List.of("person", "company")) {
            var document = service.template("project", type).block();
            assertTrue(document.data().rows().isEmpty());
            assertFalse(document.options().containsKey("spacePath"));
            var example =
                    document.references().stream()
                            .filter(sheet -> sheet.name().equals("填写示例"))
                            .findFirst()
                            .orElseThrow();
            assertEquals(document.data().columns(), example.columns());
            assertEquals(1, example.rows().size());
            assertNotNull(
                    example.rows()
                            .get(0)
                            .get("person".equals(type) ? "personName" : "companyName"));
        }
    }

    @Test
    void unrecognizedDictionaryLastRowNeverCallsDomainImporter() {
        when(scope.archiveName("project", CrudAssetPermission.read)).thenReturn(Mono.just("5G园区"));
        when(dictionary.items(anyString())).thenReturn(Mono.just(List.of()));
        when(dictionary.items("house-type"))
                .thenReturn(Mono.just(List.of(item("house-type", "住宅", "residential"))));
        when(dictionary.items("house-state"))
                .thenReturn(Mono.just(List.of(item("house-state", "自住", "occupied"))));
        var one = ArchiveImportMatcherTest.house("101", "园区/101");
        var two = ArchiveImportMatcherTest.house("102", "园区/102");
        one.setRoom(true);
        two.setRoom(true);
        when(houses.export(eq("project"), isNull(), any())).thenReturn(Mono.just(List.of(one, two)));
        var rows =
                List.<Map<String, Object>>of(
                        Map.of(
                                "spacePath",
                                "园区/101",
                                "houseType",
                                "住宅",
                                "houseState",
                                "自住",
                                "billingArea",
                                "100"),
                        Map.of(
                                "spacePath",
                                "园区/102",
                                "houseType",
                                "未知类型",
                                "houseState",
                                "自住",
                                "billingArea",
                                "100"));
        var doc =
                new ArchiveExcel.Document(
                        "x.xlsx",
                        new ArchiveExcel.SheetData(
                                "房间",
                                org.jetlinks.pro.property.base.excel.ArchiveImportSchema.columns(
                                        "house"),
                                rows),
                        List.of(new ArchiveExcel.SheetData("公区", org.jetlinks.pro.property.base.excel.ArchiveImportSchema.columns("公区"), List.of()),
                                new ArchiveExcel.SheetData("车位", org.jetlinks.pro.property.base.excel.ArchiveImportSchema.columns("车位"), List.of())));
        var file = mock(FilePart.class);
        when(file.filename()).thenReturn("x.xlsx");
        when(file.content()).thenReturn(ArchiveExcel.write(doc));
        StepVerifier.create(service.importHouses("project", file))
                .expectErrorSatisfies(
                        error -> {
                            assertInstanceOf(BusinessException.class, error);
                            assertEquals(3, ((BusinessException) error).getArgs()[0]);
                        })
                .verify();
        verify(houses, never()).importRows(anyString(), anyList());
    }

    @Test
    void parkingQueriesRespectTheNearestTypedGarageWithoutAnArchive() {
        var domain = new PropertyHouseService(scope, dictionary, null, null);
        var nodes = new ArrayList<PropertySpaceEntity>();
        for (String[] values : List.of(
                new String[]{"garage", "project", "space-parking-area"},
                new String[]{"empty", "project", "space-parking-area"},
                new String[]{"floor", "garage", "space-floor"},
                new String[]{"slot", "floor", "space-parking-space"},
                new String[]{"room", "garage", "space-room"},
                new String[]{"nested", "garage", "space-parking-area"},
                new String[]{"other", "nested", "space-parking-space"})) {
            var node = new PropertySpaceEntity();
            node.setId(values[0]);
            node.setName(values[0]);
            node.setFullName(values[0]);
            node.setParentId(values[1]);
            node.setSpaceKind(values[2]);
            nodes.add(node);
        }
        when(scope.spaces(eq("project"), nullable(String.class), eq(CrudAssetPermission.read)))
                .thenReturn(Mono.just(nodes));
        assertEquals(List.of("empty", "garage", "nested"), domain.parkingOptions("project", null)
                .block().stream().map(option -> option.id()).toList());
        assertEquals(List.of("slot"), domain.parkingOptions("project", "garage")
                .block().stream().map(option -> option.id()).toList());
        assertEquals(List.of("other"), domain.parkingOptions("project", "nested")
                .block().stream().map(option -> option.id()).toList());
        assertEquals(List.of(), domain.parkingOptions("project", "empty").block());
        assertEquals(List.of(), domain.parkingOptions("project", "floor").block());
    }

    @Test
    void roomProfileCanBeSavedWithProjectAccessAndNoRoomWriteGrant() {
        org.hswebframework.ezorm.rdb.mapping.ReactiveRepository<PropertyHouseEntity, String> repo =
                mock(org.hswebframework.ezorm.rdb.mapping.ReactiveRepository.class);
        var domain = new PropertyHouseService(scope, dictionary, repo, null);
        var room = new PropertySpaceEntity();
        room.setId("101");
        room.setRootId("project");
        room.setSpaceKind("space-room");
        when(scope.lock("project")).thenReturn(Mono.empty());
        when(scope.space("project", "101", CrudAssetPermission.read)).thenReturn(Mono.just(room));
        when(scope.authenticated()).thenReturn(Mono.just(new org.jetlinks.pro.test.web.TestAuthentication("editor")));
        when(repo.findById("101")).thenReturn(Mono.empty());
        when(repo.insert(any(PropertyHouseEntity.class))).thenReturn(Mono.just(1));
        when(dictionary.validateSelection(anyString(), anyString(), isNull())).thenReturn(Mono.empty());
        var input = new PropertyHouseService.HouseWrite(0L, "residential", "occupied",
                java.math.BigDecimal.TEN, null, null, null, null, "101");

        var result = domain.save("project", "101", input).block();
        assertTrue(result.getCompleted());
        assertEquals("101", result.getSpaceId());
        assertEquals("project", result.getProjectId());
        verify(repo).insert(any(PropertyHouseEntity.class));
    }

    @Test
    void inaccessibleProjectOrForeignRoomIsRejectedBeforeWriting() {
        org.hswebframework.ezorm.rdb.mapping.ReactiveRepository<PropertyHouseEntity, String> repo =
                mock(org.hswebframework.ezorm.rdb.mapping.ReactiveRepository.class);
        var domain = new PropertyHouseService(scope, dictionary, repo, null);
        var input = new PropertyHouseService.HouseWrite(0L, "residential", "occupied",
                java.math.BigDecimal.TEN, null, null, null, null, "101");
        var denied = new org.hswebframework.web.authorization.exception.AccessDenyException.NoStackTrace();
        when(scope.lock("denied")).thenReturn(Mono.error(denied));
        when(scope.space("denied", "101", CrudAssetPermission.read)).thenReturn(Mono.empty());
        StepVerifier.create(domain.save("denied", "101", input)).expectErrorMatches(e -> e == denied).verify();

        when(scope.lock("project")).thenReturn(Mono.empty());
        var foreign = ArchiveScope.error("space_not_found", 404);
        when(scope.space("project", "101", CrudAssetPermission.read)).thenReturn(Mono.error(foreign));
        StepVerifier.create(domain.save("project", "101", input)).expectErrorMatches(e -> e == foreign).verify();
        verifyNoInteractions(repo, dictionary);
    }

    @Test
    void deniedProjectCannotDownloadHouseTemplateOrImportRows() {
        var denied = new org.hswebframework.web.authorization.exception.AccessDenyException.NoStackTrace();
        when(scope.archiveName("denied", CrudAssetPermission.read)).thenReturn(Mono.error(denied));
        StepVerifier.create(service.template("denied", "house")).expectErrorMatches(e -> e == denied).verify();
        var file = mock(FilePart.class);
        when(file.filename()).thenReturn("rooms.xlsx");
        when(file.content()).thenReturn(reactor.core.publisher.Flux.empty());
        StepVerifier.create(service.importHouses("denied", file)).expectErrorMatches(e -> e == denied).verify();
        verifyNoInteractions(houses, dictionary);
    }

    @Test
    void nonRoomProfilesUseTheAuthorizedKindAndIgnoreRoomFields() {
        org.hswebframework.ezorm.rdb.mapping.ReactiveRepository<PropertyHouseEntity, String> repo =
                mock(org.hswebframework.ezorm.rdb.mapping.ReactiveRepository.class);
        var domain = new PropertyHouseService(scope, dictionary, repo, null);
        when(scope.lock("project")).thenReturn(Mono.empty());
        when(scope.authenticated()).thenReturn(Mono.just(new org.jetlinks.pro.test.web.TestAuthentication("editor")));
        when(repo.findById(anyString())).thenReturn(Mono.empty());
        when(repo.insert(any(PropertyHouseEntity.class))).thenReturn(Mono.just(1));
        for (String kind : List.of("space-parking-space", "space-common-area", "space-site", "space-parking-area")) {
            var node = new PropertySpaceEntity();
            node.setId(kind);
            node.setSpaceKind(kind);
            node.setRootId("project");
            when(scope.space("project", kind, CrudAssetPermission.read)).thenReturn(Mono.just(node));
            var input = new PropertyHouseService.HouseWrite(0L, "residential", "occupied",
                    java.math.BigDecimal.TEN, java.math.BigDecimal.ONE, null, 42L, "备注", kind, " 产权 ", " 绿化 ");
            if ("space-parking-area".equals(kind)) {
                StepVerifier.create(domain.save("project", kind, input))
                        .expectErrorMatches(e -> "error.property_archive_unsupported_space".equals(e.getMessage()))
                        .verify();
                continue;
            }
            boolean parking = kind.equals("space-parking-space");
            var saved = domain.save("project", kind, input).block();
            assertTrue(saved.getCompleted());
            assertEquals(parking ? "parking" : "publicArea", saved.getHouseType());
            assertEquals(parking ? "产权" : null, saved.getParkingNature());
            assertEquals(parking ? null : "绿化", saved.getCommonUse());
            assertEquals(java.math.BigDecimal.TEN, saved.getBillingArea());
            assertEquals("备注", saved.getRemark());
            assertNull(saved.getBuildingArea());
            assertNull(saved.getDeliveryDate());
        }
        verify(repo, times(3)).insert(any(PropertyHouseEntity.class));
        verifyNoInteractions(dictionary);
    }

    @Test
    void houseDomainPreflightsAllRowsBeforeFirstSave() {
        var dictionary = mock(SaasArchiveDictionary.class);
        org.hswebframework.ezorm.rdb.mapping.ReactiveRepository<PropertyHouseEntity, String> repo =
                mock(org.hswebframework.ezorm.rdb.mapping.ReactiveRepository.class);
        when(repo.findById(anyString())).thenReturn(Mono.empty());
        var service =
                spy(
                        new PropertyHouseService(
                                scope,
                                dictionary,
                                repo,
                                mock(
                                        org.hswebframework.ezorm.rdb.mapping.ReactiveRepository
                                                .class)));
        when(scope.lock("project")).thenReturn(Mono.empty());
        var room = new PropertySpaceEntity();
        room.setSpaceKind("space-room");
        when(scope.space("project", "101", CrudAssetPermission.read)).thenReturn(Mono.just(room));
        var site = new PropertySpaceEntity();
        site.setSpaceKind("space-site");
        site.setLeaf(true);
        when(scope.space("project", "102", CrudAssetPermission.read)).thenReturn(Mono.just(site));
        var first = new PropertyHouseService.HouseView();
        first.setProjectId("project");
        first.setVersion(0L);
        first.setCompleted(false);
        doReturn(Mono.just(first)).when(service).detail("project", "101");
        when(dictionary.validateSelection(anyString(), anyString(), isNull()))
                .thenReturn(Mono.empty());
        var one =
                new PropertyHouseService.HouseWrite(
                        0L,
                        "residential",
                        "occupied",
                        java.math.BigDecimal.TEN,
                        null,
                        null,
                        null,
                        null,
                        "101");
        var two =
                new PropertyHouseService.HouseWrite(
                        0L,
                        "residential",
                        "occupied",
                        java.math.BigDecimal.TEN,
                        null,
                        null,
                        null,
                        null,
                        "102");
        var rows = new ArrayList<>(Collections.nCopies(1001, one));
        rows.set(1, two);
        StepVerifier.create(service.importRows("project", rows))
                .expectErrorSatisfies(
                        error -> {
                            assertInstanceOf(BusinessException.class, error);
                            assertEquals(3, ((BusinessException) error).getArgs()[0]);
                        })
                .verify();
        verify(service, never()).save(anyString(), anyString(), any());
        verify(service, never()).detail("project", "102");
        StepVerifier.create(service.save("project", "102", two))
                .expectErrorMatches(error -> error instanceof BusinessException
                        && "error.property_archive_common_use".equals(error.getMessage()))
                .verify();
    }

    @Test
    void customerDomainValidatesLastRowBeforeAnyProfileOrRecordInsert() {
        org.hswebframework.ezorm.rdb.mapping.ReactiveRepository<PropertyCustomerEntity, String>
                customerRepo = mock(org.hswebframework.ezorm.rdb.mapping.ReactiveRepository.class);
        org.hswebframework.ezorm.rdb.mapping.ReactiveRepository<
                        PropertyCustomerRelationshipEntity, String>
                relationRepo =
                        mock(
                                org.hswebframework.ezorm.rdb.mapping.ReactiveRepository.class,
                                RETURNS_DEEP_STUBS);
        org.hswebframework.ezorm.rdb.mapping.ReactiveRepository<PropertyUserEntity, String>
                userRepo = mock(org.hswebframework.ezorm.rdb.mapping.ReactiveRepository.class);
        var domain =
                new PropertyCustomerService(
                        customerRepo, relationRepo, userRepo, scope, dictionary, houses);
        when(scope.customerSpaces("project", null, CrudAssetPermission.save))
                .thenReturn(Mono.just(List.of()));
        when(scope.lock("project")).thenReturn(Mono.empty());
        var auth = new org.hswebframework.web.authorization.simple.SimpleAuthentication();
        when(scope.authenticated()).thenReturn(Mono.just(auth));
        var user = new PropertyUserEntity();
        user.setStatus((byte) 1);
        user.setDeleted(false);
        when(userRepo.findById(anyString())).thenReturn(Mono.just(user));
        when(customerRepo.findById(anyString())).thenReturn(Mono.empty());
        org.hswebframework.ezorm.rdb.mapping.ReactiveQuery<PropertyCustomerRelationshipEntity>
                query =
                        mock(
                                org.hswebframework.ezorm.rdb.mapping.ReactiveQuery.class,
                                RETURNS_SELF);
        when(relationRepo.createQuery()).thenReturn(query);
        when(query.count()).thenReturn(Mono.just(0));
        when(dictionary.validateSelection("customer-nature", "owner", null))
                .thenReturn(Mono.empty());
        when(houses.requireCompleted("project", "101", CrudAssetPermission.save))
                .thenReturn(Mono.just(new PropertyHouseEntity()));
        when(houses.requireCompleted("project", "102", CrudAssetPermission.save))
                .thenReturn(
                        Mono.error(new BusinessException.NoStackTrace("house-incomplete", 409)));
        var first = person("alice", "101");
        var second = person("bob", "102");
        try (var assets = mockStatic(org.jetlinks.pro.assets.AssetsHolder.class)) {
            assets.when(
                            () ->
                                    org.jetlinks.pro.assets.AssetsHolder.assertPermission(
                                            any(org.jetlinks.pro.assets.AssetType.class),
                                            anyString(),
                                            any(CrudAssetPermission.class)))
                    .thenReturn(Mono.empty());
            var rows = new ArrayList<>(Collections.nCopies(1001, first));
            rows.set(1, second);
            StepVerifier.create(domain.importCustomers("project", rows))
                    .expectErrorSatisfies(
                            error -> {
                                assertInstanceOf(BusinessException.class, error);
                                assertEquals(3, ((BusinessException) error).getArgs()[0]);
                            })
                    .verify();
        }
        verify(customerRepo, never()).insert(any(PropertyCustomerEntity.class));
        verify(relationRepo, never()).insert(any(PropertyCustomerRelationshipEntity.class));
    }

    private static org.jetlinks.pro.property.base.customer.CustomerRequests.Create person(
            String user, String space) {
        var row = new org.jetlinks.pro.property.base.customer.CustomerRequests.Create();
        row.setUserId(user);
        row.setCustomerType("person");
        row.setName(user);
        row.setTelephone("001");
        row.setSpaceId(space);
        row.setNature("owner");
        return row;
    }

    private static SaasArchiveDictionary.Option item(String code, String text, String value) {
        return new SaasArchiveDictionary.Option(code, value, text, true);
    }
}
