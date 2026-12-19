package org.jetlinks.pro.property.base.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.customer.CustomerRequests;
import org.jetlinks.pro.property.base.excel.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.multipart.FilePart;

import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.*;

class ArchiveCustomerImportTest {
    final ArchiveScope scope = mock(ArchiveScope.class);
    final PropertyHouseService houses = mock(PropertyHouseService.class);
    final PropertyCustomerService customers = mock(PropertyCustomerService.class);
    final SaasArchiveDictionary dictionaries = mock(SaasArchiveDictionary.class);
    final ArchiveExcelService service =
            new ArchiveExcelService(scope, houses, customers, dictionaries);

    @BeforeEach
    void references() {
        when(scope.archiveName("project", CrudAssetPermission.read)).thenReturn(Mono.just("测试项目"));
        var house = ArchiveImportMatcherTest.house("101", "园区/101");
        house.setRoom(true);
        house.setCompleted(true);
        when(houses.export(eq("project"), isNull(), any())).thenReturn(Mono.just(List.of(house)));
        when(dictionaries.items(anyString())).thenReturn(Mono.just(List.of()));
        when(dictionaries.items("customer-nature")).thenReturn(
                Mono.just(List.of(new SaasArchiveDictionary.Option("customer-nature", "owner", "业主", true))));
        when(dictionaries.items("customer-industry")).thenReturn(Mono.just(List.of(
                new SaasArchiveDictionary.Option("customer-industry", "new-code", "新业态", true),
                new SaasArchiveDictionary.Option("customer-industry", "disabled", "已停用", false))));
        when(customers.importCustomers(eq("project"), anyList()))
                .thenReturn(Mono.just(new CustomerRequests.ImportResult(1)));
    }

    @Test
    void missingMoveInDateStopsTheEntireFileBeforeCreation() {
        var incomplete = person("未填日期");
        incomplete.remove("moveInDate");
        org.junit.jupiter.api.Assertions.assertThrows(org.hswebframework.web.exception.BusinessException.class,
                () -> service.importCustomers("project", "person",
                        file("person", List.of(person("第一行"), incomplete))).block());
        org.mockito.Mockito.verify(customers, org.mockito.Mockito.never()).importCustomers(org.mockito.ArgumentMatchers.anyString(), anyList());
    }

    @Test
    void personalFileConvertsNamesAndDictionaryBeforeSingleDomainCall() {
        service.importCustomers("project", "person", file("person", List.of(person("张三")))).block();
        verify(customers)
                .importCustomers(
                        eq("project"),
                        argThat(
                                rows -> {
                                    var row = rows.get(0);
                                    assertNull(row.getUserId());
                                    assertEquals("张三", row.getName());
                                    assertEquals("2026-02-01", row.getMoveInDate());
                                    assertEquals("101", row.getSpaceId());
                                    assertEquals("owner", row.getNature());
                                    assertEquals("001", row.getTelephone());
                                    assertEquals("001", row.getAccount().getUsername());
                                    assertEquals("example-only", row.getAccount().getPassword());
                                    assertEquals("补充地址", row.getAddress());
                                    return true;
                                }));
    }

    @Test
    void corporateFileHasNoPersonalNature() {
        service.importCustomers(
                        "project",
                        "company",
                        file(
                                "company",
                                List.of(
                                        Map.ofEntries(
                                                Map.entry("spacePath", "园区/101"),
                                                Map.entry("companyName", "测试企业"),
                                                Map.entry("companyTelephone", "002"),
                                                Map.entry("creditCode", "000001"),
                                                Map.entry("contactName", "经办人"),
                                                Map.entry("contactMobile", "003"),
                                                Map.entry("initialPassword", "example-only"),
                                                Map.entry("confirmPassword", "example-only"),
                                                Map.entry("industry", "新业态"),
                                                Map.entry("customerStatus", "在营"),
                                                Map.entry("entryDate", "2026-03-01")))))
                .block();
        verify(customers)
                .importCustomers(
                        eq("project"),
                        argThat(
                                rows -> {
                                    var row = rows.get(0);
                                    assertNull(row.getUserId());
                                    assertEquals("测试企业", row.getName());
                                    assertEquals("2026-03-01", row.getMoveInDate());
                                    assertEquals("new-code", row.getIndustry());
                                    assertEquals("operating", row.getCustomerStatus());
                                    assertEquals("003", row.getAccount().getUsername());
                                    assertEquals("000001", row.getCreditCode());
                                    assertNull(row.getNature());
                                    return true;
                                }));
    }

    @Test
    void lastUnmatchedRoomPreventsAnyDomainWriteAndReportsRow() {
        var invalid = person("未匹配");
        invalid.put("spacePath", "园区/999");
        StepVerifier.create(
                        service.importCustomers(
                                "project",
                                "person",
                                file("person", List.of(person("张三"), invalid))))
                .expectErrorSatisfies(
                        error -> {
                            assertInstanceOf(BusinessException.class, error);
                            assertEquals(3, ((BusinessException) error).getArgs()[0]);
                        })
                .verify();
        verify(customers, never()).importCustomers(anyString(), anyList());
    }

    @Test
    void wrongTypeAndLegacyTemplatesCannotBeImported() {
        StepVerifier.create(
                        service.importCustomers(
                                "project", "company", file("person", List.of(person("张三")))))
                .expectError(BusinessException.class)
                .verify();
        verify(customers, never()).importCustomers(anyString(), anyList());
    }

    @Test
    void unauthorizedProjectDoesNotReadMatchingReferencesOrWrite() {
        when(scope.archiveName("project", CrudAssetPermission.read))
                .thenReturn(Mono.error(new BusinessException.NoStackTrace("denied", 403)));
        StepVerifier.create(
                        service.importCustomers(
                                "project", "person", file("person", List.of(person("张三")))))
                .expectError(BusinessException.class)
                .verify();
        verifyNoInteractions(houses, dictionaries);
        verify(customers, never()).importCustomers(anyString(), anyList());
    }

    @Test
    void templateSeparatesPersonalAndCompanyAndSuppliesOnlyBusinessNames() {
        var personal = service.template("project", "person").block();
        assertEquals(ArchiveImportSchema.columns("person"), personal.data().columns());
        assertEquals(List.of("园区/101"), personal.options().get("spacePath"));
        assertTrue(
                personal.references().stream()
                        .flatMap(s -> s.columns().stream())
                        .noneMatch(s -> s.endsWith("Id")));
        var company = service.template("project", "company").block();
        assertEquals(ArchiveImportSchema.columns("company"), company.data().columns());
        assertEquals(List.of("新业态"), company.options().get("industry"));
        assertFalse(company.data().columns().contains("shortName"));
        assertEquals(List.of("在营", "退租", "已迁出"), company.options().get("customerStatus"));
    }

    @Test
    void parkingFollowsNearestGarageAndInvalidPastesAreRejectedBeforeWriting() {
        var garage = ArchiveImportMatcherTest.house("g", "园区/车场");
        garage.setSpaceKind("space-parking-area");
        var floor = ArchiveImportMatcherTest.house("f", "园区/车场/负一层");
        floor.setParentId("g");
        floor.setName("负一层");
        var slot = ArchiveImportMatcherTest.house("s", "园区/车场/负一层/01");
        slot.setName("01");
        slot.setParentId("f");
        slot.setSpaceKind("space-parking-space");
        when(houses.export(eq("project"), isNull(), any())).thenReturn(Mono.just(List.of(
                garage, floor, slot, ArchiveImportMatcherTest.room("101", "园区/101"))));
        var options = service.template("project", "person").block().options();
        assertEquals(List.of("园区/车场"), options.get("parkingArea"));
        assertEquals(List.of("负一层 / 01"), options.get("_parking_1"));
        var row = person("张三");
        row.put("parkingArea", "园区/车场");
        row.put("parkingSpace", "负一层 / 01");
        row.put("personalPlates", "渝a12345，渝B12345,渝A12345");
        row.put("primaryPayer", "否");
        row.put("resident", "是");
        for (var wrong : Map.of("parkingSpace", "02", "gender", "其他", "resident", "1").entrySet()) {
            var invalid = new HashMap<>(row);
            invalid.put(wrong.getKey(), wrong.getValue());
            var ex = assertThrows(BusinessException.class, () -> service.importCustomers("project",
                    "person", file("person", List.of(row, invalid))).block());
            assertEquals(3, ex.getArgs()[0]);
        }
        verifyNoInteractions(customers);
        service.importCustomers("project", "person", file("person", List.of(row))).block();
        verify(customers).importCustomers(eq("project"), argThat(rows -> {
            var input = rows.get(0);
            assertEquals("g", input.getParkingAreaId());
            assertEquals("s", input.getParkingSpaceId());
            assertEquals("渝A12345,渝B12345", input.getPlateNumbers());
            assertTrue(input.getResident());
            assertFalse(input.getPrimaryPayer());
            return true;
        }));
    }

    @Test
    void mismatchedPasswordsDoNotReachDomainOrLeakInput() {
        var row = person("张三");
        row.put("confirmPassword", "different");
        var ex = assertThrows(BusinessException.class, () -> service.importCustomers("project",
                "person", file("person", List.of(row))).block());
        assertEquals("error.property_excel_password_mismatch", ex.getMessage());
        assertArrayEquals(new Object[] {2}, ex.getArgs());
        verifyNoInteractions(customers);
    }

    static Map<String, Object> person(String name) {
        var row = new HashMap<>(ArchiveImportMatcherTest.person(name, "001"));
        row.put("initialPassword", "example-only");
        row.put("confirmPassword", "example-only");
        row.put("nature", "业主");
        row.put("moveInDate", "2026-02-01");
        row.put("address", "补充地址");
        return row;
    }

    static FilePart file(String type, List<Map<String, Object>> rows) {
        var file = mock(FilePart.class);
        when(file.filename()).thenReturn("客户.xlsx");
        when(file.content())
                .thenReturn(
                        ArchiveExcel.write(
                                new ArchiveExcel.Document(
                                        "客户.xlsx",
                                        new ArchiveExcel.SheetData(
                                                "导入数据", ArchiveImportSchema.columns(type), rows),
                                        List.of())));
        return file;
    }
}
