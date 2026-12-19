package org.jetlinks.pro.property.base.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.entity.*;
import org.jetlinks.pro.property.base.excel.ArchiveExcel;
import org.jetlinks.pro.property.base.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Mono;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.*;

/** HTTP 文件契约测试；真实Excel编解码，领域资产和事务在持久化测试中验证。 */
class ArchiveExcelControllerTest {
    final ArchiveScope scope = mock(ArchiveScope.class);
    final PropertyHouseService houses = mock(PropertyHouseService.class);
    final PropertyCustomerService customers = mock(PropertyCustomerService.class);
    final PropertyUserService users = mock(PropertyUserService.class);
    final SaasArchiveDictionary dictionary = mock(SaasArchiveDictionary.class);
    final ArchiveExcelService excel =
            new ArchiveExcelService(scope, houses, customers, users, dictionary);
    final WebTestClient client =
            WebTestClient.bindToController(
                            new PropertyHouseController(houses, excel, mock(org.jetlinks.pro.property.base.command.PropertyHouseholdCommandSupport.class)),
                            new PropertyCustomerController(customers, excel, mock(org.jetlinks.pro.property.base.command.PropertyHouseholdCommandSupport.class)))
                    .build();

    @BeforeEach
    void fixtures() {
        when(scope.archiveName("project", CrudAssetPermission.read)).thenReturn(Mono.just("5G园区"));
        when(dictionary.items(anyString())).thenReturn(Mono.just(List.of()));
        when(dictionary.items("house-type"))
                .thenReturn(Mono.just(List.of(item("house-type", "住宅", "residential"))));
        when(dictionary.items("house-state"))
                .thenReturn(Mono.just(List.of(item("house-state", "自住", "occupied"))));
    }

    @Test
    void archiveTemplateRequiresProjectId() {
        client.get().uri("/property/house/template.xlsx?rootId=space-root")
                .exchange().expectStatus().isBadRequest();
        client.get().uri("/property/customer/template.xlsx?rootId=space-root&customerType=person")
                .exchange().expectStatus().isBadRequest();
    }

    @Test
    void templateHasThreeVisibleSheetsWithRequiredHeadersAndExamples() throws Exception {
        var house = new PropertyHouseService.HouseView();
        house.setRoom(true);
        house.setSpaceId("00101");
        house.setName("101");
        house.setFullName("园区/1栋/101");
        house.setCompleted(false);
        when(houses.export(eq("project"), isNull(), any())).thenReturn(Mono.just(List.of(house)));
        byte[] bytes =
                client.get()
                        .uri("/property/house/template.xlsx?projectId=project")
                        .exchange()
                        .expectStatus()
                        .isOk()
                        .expectHeader()
                        .contentType(
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                        .expectHeader()
                        .valueMatches("Content-Disposition", "attachment;.*")
                        .expectBody(byte[].class)
                        .returnResult()
                        .getResponseBody();
        try (var workbook =
                org.apache.poi.ss.usermodel.WorkbookFactory.create(
                        new ByteArrayInputStream(bytes))) {
            var names = List.of("房间", "公区", "车位");
            for (int i = 0; i < names.size(); i++) {
                var sheet = workbook.getSheetAt(i);
                assertEquals(names.get(i), sheet.getSheetName());
                assertEquals(1, sheet.getLastRowNum());
                assertTrue(sheet.getRow(1).getCell(0).getStringCellValue().contains("示例"));
                assertEquals(i == 0 ? 7 : 4, sheet.getRow(0).getLastCellNum());
                assertEquals(i == 0 ? 3 : 1, sheet.getDataValidations().size());
                assertTrue(sheet.getDataValidations().stream().anyMatch(v ->
                        v.getRegions().getCellRangeAddresses()[0].getFirstColumn() == 0));
                for (var cell : sheet.getRow(0)) {
                    var font = workbook.getFontAt(cell.getCellStyle().getFontIndex());
                    assertEquals(cell.getColumnIndex() < (i == 0 ? 4 : 3)
                            ? org.apache.poi.ss.usermodel.IndexedColors.RED.getIndex()
                            : org.apache.poi.ss.usermodel.IndexedColors.BLACK.getIndex(), font.getColor());
                }
            }
            for (int i = 3; i < workbook.getNumberOfSheets(); i++) assertTrue(workbook.isSheetVeryHidden(i));
        }
    }

    @Test
    void houseExportKeepsPathAndBusinessDataWithoutInternalSpaceColumns() throws Exception {
        var house = new PropertyHouseService.HouseView();
        house.setSpaceId("00101");
        house.setName("101");
        house.setFullName("园区/1栋/101");
        house.setHouseType("residential");
        house.setHouseState("occupied");
        house.setBillingArea(new BigDecimal("123.45"));
        house.setCompleted(true);
        when(houses.exportArchive(eq("project"), eq("building"), any()))
                .thenReturn(Mono.just(List.of(house)));
        byte[] bytes =
                client.post()
                        .uri("/property/house/_export?projectId=project&spaceId=building")
                        .bodyValue(new QueryParamEntity())
                        .exchange()
                        .expectStatus()
                        .isOk()
                        .expectHeader()
                        .contentType(
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                        .expectBody(byte[].class)
                        .returnResult()
                        .getResponseBody();
        try (var book =
                org.apache.poi.ss.usermodel.WorkbookFactory.create(
                        new ByteArrayInputStream(bytes))) {
            var sheet = book.getSheetAt(0);
            var values = new LinkedHashMap<String, String>();
            var formatter = new org.apache.poi.ss.usermodel.DataFormatter();
            for (var cell : sheet.getRow(0)) {
                values.put(cell.getStringCellValue(),
                        formatter.formatCellValue(sheet.getRow(1).getCell(cell.getColumnIndex())));
            }
            assertEquals(List.of("完整房屋路径（只读）", "房屋类型", "房态", "计费面积（㎡）",
                            "建筑面积（㎡）", "套内面积（㎡）", "备注", "车位性质", "公区用途", "房屋资料状态"),
                    new ArrayList<>(values.keySet()));
            assertEquals("园区/1栋/101", values.get("完整房屋路径（只读）"));
            assertEquals("住宅", values.get("房屋类型"));
            assertEquals("自住", values.get("房态"));
            assertEquals("123.45", values.get("计费面积（㎡）"));
            assertEquals("已完善", values.get("房屋资料状态"));
        }
    }

    @Test
    void multipartOriginalWorkbookIsConvertedOnBackendAndReturnsCount() {
        var house = new PropertyHouseService.HouseView();
        house.setSpaceId("00101");
        house.setFullName("园区/1栋/101");
        house.setRoom(true);
        var common = new PropertyHouseService.HouseView();
        common.setSpaceId("garden");
        common.setFullName("园区/草坪");
        common.setSpaceKind("space-site");
        var parking = new PropertyHouseService.HouseView();
        parking.setSpaceId("park");
        parking.setFullName("园区/A001");
        parking.setSpaceKind("space-parking-space");
        when(houses.export(eq("project"), isNull(), any())).thenReturn(Mono.just(List.of(house, common, parking)));
        var document =
                new ArchiveExcel.Document(
                        "房屋.xlsx",
                        new ArchiveExcel.SheetData(
                                "房间",
                                org.jetlinks.pro.property.base.excel.ArchiveImportSchema.columns(
                                        "house"),
                                List.of(
                                        Map.of(
                                                "spacePath",
                                                "园区/1栋/101",
                                                "houseType",
                                                "住宅",
                                                "houseState",
                                                "自住",
                                                "billingArea",
                                                new BigDecimal("123.45")))),
                        List.of(
                                new ArchiveExcel.SheetData("公区",
                                        org.jetlinks.pro.property.base.excel.ArchiveImportSchema.columns("公区"),
                                        List.of(Map.of("spacePath", "园区/草坪", "commonUse", "绿化", "billingArea", "30"))),
                                new ArchiveExcel.SheetData("车位",
                                        org.jetlinks.pro.property.base.excel.ArchiveImportSchema.columns("车位"),
                                        List.of(Map.of("spacePath", "园区/A001", "parkingNature", "产权", "billingArea", "15")))));
        var buffer =
                org.springframework.core.io.buffer.DataBufferUtils.join(
                                ArchiveExcel.write(document))
                        .block();
        byte[] bytes;
        try {
            bytes = new byte[buffer.readableByteCount()];
            buffer.read(bytes);
        } finally {
            org.springframework.core.io.buffer.DataBufferUtils.release(buffer);
        }
        var multipart = new MultipartBodyBuilder();
        multipart.part("file", new ByteArrayResource(bytes)).filename("房屋.xlsx");
        when(houses.importRows(eq("project"), anyList()))
                .thenAnswer(
                        call -> {
                            List<PropertyHouseService.HouseWrite> rows = call.getArgument(1);
                            assertEquals("00101", rows.get(0).spaceId());
                            assertEquals("residential", rows.get(0).houseType());
                            assertEquals(
                                    0,
                                    new BigDecimal("123.45").compareTo(rows.get(0).billingArea()));
                            assertEquals("garden", rows.get(1).spaceId());
                            assertEquals("绿化", rows.get(1).commonUse());
                            assertEquals("park", rows.get(2).spaceId());
                            assertEquals("产权", rows.get(2).parkingNature());
                            return Mono.just(new PropertyHouseService.ImportResult(3));
                        });
        client.post()
                .uri("/property/house/_import?projectId=project")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .bodyValue(multipart.build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.count")
                .isEqualTo(3);
        verify(houses).importRows(eq("project"), anyList());
        client.post()
                .uri("/property/house/_import?projectId=project")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(List.of())
                .exchange()
                .expectStatus()
                .isEqualTo(415);
    }

    @Test
    void historyExportReturnsXlsxAndPreservesDeletedCustomerAndRelationshipDates()
            throws Exception {
        var customer = new PropertyCustomerEntity();
        customer.setId("customer");
        customer.setUserId("001");
        customer.setName("旧客户");
        customer.setTelephone("001234");
        customer.setDeleted(true);
        customer.setCustomerType("person");
        var link = new org.jetlinks.pro.property.base.customer.RelationshipView();
        link.setId("relation");
        link.setCustomer(customer);
        link.setSpaceId("room");
        link.setStartTime(1000L);
        link.setEndTime(2000L);
        link.setEndReason("搬离");
        when(customers.exportHistory(eq("project"), eq("room"), any()))
                .thenReturn(Mono.just(List.of(link)));
        byte[] bytes =
                client.post()
                        .uri(
                                "/property/customer/_export?projectId=project&spaceId=room&history=true")
                        .bodyValue(new QueryParamEntity())
                        .exchange()
                        .expectStatus()
                        .isOk()
                        .expectHeader()
                        .contentType(
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                        .expectBody(byte[].class)
                        .returnResult()
                        .getResponseBody();
        try (var book =
                org.apache.poi.ss.usermodel.WorkbookFactory.create(
                        new ByteArrayInputStream(bytes))) {
            var sheet = book.getSheetAt(0);
            var byHeader = new HashMap<String, String>();
            for (var cell : sheet.getRow(0))
                byHeader.put(
                        cell.getStringCellValue(),
                        sheet.getRow(1).getCell(cell.getColumnIndex()).getStringCellValue());
            assertEquals("旧客户", byHeader.get("姓名或企业名称"));
            assertEquals("001234", byHeader.get("联系电话"));
            assertEquals("搬离", byHeader.get("结束原因"));
            assertEquals("relation", byHeader.get("关联标识"));
            assertTrue(byHeader.get("结束时间").contains("1970-01-01"));
        }
    }

    private static SaasArchiveDictionary.Option item(String type, String text, String value) {
        return new SaasArchiveDictionary.Option(type, value, text, true);
    }
}
