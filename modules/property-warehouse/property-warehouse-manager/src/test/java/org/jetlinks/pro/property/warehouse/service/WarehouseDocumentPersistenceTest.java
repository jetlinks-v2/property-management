package org.jetlinks.pro.property.warehouse.service;

import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService.Line;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService.Request;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueSource;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Complete;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Create;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Detail;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.LineInput;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Reject;
import org.jetlinks.pro.property.warehouse.model.WarehouseKind;
import org.jetlinks.pro.property.warehouse.model.WarehouseListQuery;
import org.jetlinks.pro.property.warehouse.model.WarehouseMasterRequests.Input;
import org.jetlinks.pro.property.warehouse.web.WarehouseDocumentController;
import org.jetlinks.pro.property.warehouse.web.WarehouseIssueController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.jetlinks.pro.property.warehouse.model.WarehouseKind.COUNT;
import static org.jetlinks.pro.property.warehouse.model.WarehouseKind.IN;
import static org.jetlinks.pro.property.warehouse.model.WarehouseKind.OUT;
import static org.jetlinks.pro.property.warehouse.model.WarehouseKind.PURCHASE;
import static org.jetlinks.pro.property.warehouse.model.WarehouseKind.RESTOCK;
import static org.jetlinks.pro.property.warehouse.model.WarehouseKind.RETURN;
import static org.jetlinks.pro.property.warehouse.model.WarehouseKind.TRANSFER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = WarehouseMasterPersistenceTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class WarehouseDocumentPersistenceTest {
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final String EMPLOYEE = "employee";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WarehouseMasterPersistenceTest.database(registry);
    }

    @Autowired WarehouseMasterService masters;
    @Autowired WarehouseDocuments documents;
    @Autowired WarehouseDocumentRead read;
    @Autowired WarehouseInventory inventory;
    @Autowired WarehouseIssueService issues;

    @Test
    void httpIssueRequiresExplicitSourceAndAllowsMissingBusinessNumber() {
        var data = setup("warehouse-http");
        create(data, IN, data.origin(), null, null, null, line(data.material(), 8));
        var http = WebTestClient.bindToController(new WarehouseIssueController(issues))
                .webFilter((exchange, chain) -> chain.filter(exchange).contextWrite(access(data.project())))
                .build();
        var base = "/property/warehouse/issue";
        var project = "?projectId=" + data.project();
        http.get().uri(base + "/warehouses" + project + "&name=W1").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$[0].id").isEqualTo(data.origin());
        http.get().uri(base + "/materials" + project + "&warehouseId=" + data.origin() + "&materialName=M1")
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.total").isEqualTo(1)
                .jsonPath("$.data[0].quantity").isEqualTo(8);
        var input = new java.util.HashMap<String, Object>();
        input.put("projectId", data.project());
        input.put("warehouseId", data.origin());
        input.put("businessId", "R001");
        input.put("businessNo", "BX001");
        input.put("clientRequestId", java.util.UUID.randomUUID());
        input.put("lines", List.of(Map.of("materialId", data.material(), "quantity", 2)));
        http.post().uri(base).bodyValue(input).exchange().expectStatus().isBadRequest();
        assertBalance(data, data.origin(), data.material(), 8);
        input.put("businessType", "REPAIR");
        for (int i = 0; i < 2; i++) {
            http.post().uri(base).bodyValue(input).exchange().expectStatus().isOk().expectBody()
                    .jsonPath("$.businessType").isEqualTo("REPAIR")
                    .jsonPath("$.businessNo").isEqualTo("BX001")
                    .jsonPath("$.lines[0].remainingQuantity").isEqualTo(6);
        }
        assertBalance(data, data.origin(), data.material(), 6);
        var records = base + "/records" + project + "&businessId=R001";
        http.get().uri(records).exchange().expectStatus().isBadRequest();
        http.get().uri(records + "&businessType=REPAIR").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.total").isEqualTo(1).jsonPath("$.data[0].businessType").isEqualTo("REPAIR");
        input.put("businessType", "PATROL");
        input.put("clientRequestId", java.util.UUID.randomUUID());
        http.post().uri(base).bodyValue(input).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.businessType").isEqualTo("PATROL");
        http.get().uri(records + "&businessType=PATROL").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.total").isEqualTo(1).jsonPath("$.data[0].businessType").isEqualTo("PATROL");
        input.remove("businessNo");
        input.put("businessType", "REPAIR");
        input.put("clientRequestId", java.util.UUID.randomUUID());
        http.post().uri(base).bodyValue(input).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.businessNo").doesNotExist()
                .jsonPath("$.remark").isEqualTo("报事报修领料");
        http.get().uri(records + "&businessType=REPAIR").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.total").isEqualTo(2);
        input.remove("businessId");
        http.post().uri(base).bodyValue(input).exchange().expectStatus().isBadRequest();
        http.get().uri(base + "/materials" + project).exchange().expectStatus().isBadRequest();
        assertBalance(data, data.origin(), data.material(), 2);
    }

    @Test
    void businessIssuesUseProjectStockAndCountOnlyCompletedRestocks() {
        var data = setup("issue-source");
        var ctx = access(data.project());
        var type = WarehouseIssueSource.REPAIR;
        var request = new Request(data.project(), data.origin(), type, "order-a", "BX001",
                java.util.UUID.randomUUID(), null, List.of(new Line(data.material(), BigDecimal.valueOf(3))));
        create(data, IN, data.origin(), null, null, null, line(data.material(), 8));
        assertEquals(data.origin(), issues.listWarehouses(data.project(), "W1").single().contextWrite(ctx).block(WAIT).id());
        var available = issues.queryMaterials(data.project(), data.origin(), "M1", null, 0, 20).contextWrite(ctx).block(WAIT);
        assertEquals(1, available.getTotal());
        assertEquals(data.material(), available.getData().get(0).materialId());
        var receipt = issues.issue(request).contextWrite(ctx).block(WAIT);
        assertEquals("项目员工", receipt.recipientName());
        assertEquals("项目员工", receipt.handlerName());
        assertEquals(5, receipt.lines().get(0).remainingQuantity().intValueExact());
        assertEquals(receipt.documentId(), issues.issue(request).contextWrite(ctx).block(WAIT).documentId());
        assertBalance(data, data.origin(), data.material(), 5);
        var other = new Request(data.project(), data.origin(), type, "order-b", "BX001", request.clientRequestId(),
                null, request.lines());
        expectBusiness(issues.issue(other).contextWrite(ctx), 409);
        var filter = new WarehouseListQuery(data.project(), null, null, null, null, null, null, 0, 20,
                Map.of("businessType", "REPAIR", "businessNo", "BX00"));
        var movements = inventory.queryMovements(filter).contextWrite(ctx).block(WAIT);
        assertEquals(1, movements.getTotal());
        assertEquals("order-a", movements.getData().get(0).getBusinessId());
        var back = create(data, RESTOCK, null, null, null, receipt.documentId(), line(data.material(), 1));
        var records = issues.queryIssues(data.project(), type, "order-a", 0, 20).contextWrite(ctx);
        assertEquals(3, records.block(WAIT).getData().get(0).lines().get(0).netQuantity().intValueExact());
        complete(data, back, null, null);
        var item = records.block(WAIT).getData().get(0).lines().get(0);
        assertEquals(2, item.netQuantity().intValueExact());
        assertEquals(5, item.remainingQuantity().intValueExact());
        assertBalance(data, data.origin(), data.material(), 6);
        assertEquals(0, issues.queryIssues(data.project(), WarehouseIssueSource.PATROL, "order-a", 0, 20)
                .contextWrite(ctx).block(WAIT).getTotal());
    }

    @Test
    void allBusinessSourcesRequireAnOrderAndRejectPartialOrUnauthorizedIssues() {
        var data = setup("issue-access");
        var ctx = access(data.project());
        create(data, IN, data.origin(), null, null, null, line(data.material(), 7));
        var one = new Line(data.material(), BigDecimal.ONE);
        var bad = new Request(data.project(), data.origin(), WarehouseIssueSource.REPAIR, "a", "A1",
                java.util.UUID.randomUUID(), null, List.of(one, new Line(data.emptyMaterial(), BigDecimal.ONE)));
        expectBusiness(issues.issue(bad).contextWrite(ctx), 409);
        assertBalance(data, data.origin(), data.material(), 7);
        StepVerifier.create(issues.issue(bad).contextWrite(access("other")))
                .expectError(AccessDenyException.class).verify(WAIT);
        for (var source : WarehouseIssueSource.values()) {
            var request = new Request(data.project(), data.origin(), source, "a", "A1",
                    java.util.UUID.randomUUID(), null, List.of(one));
            if (source == WarehouseIssueSource.MANUAL) {
                expectBusiness(issues.issue(request).contextWrite(ctx), 400);
                continue;
            }
            var missing = new Request(data.project(), data.origin(), source, null, "A1",
                    java.util.UUID.randomUUID(), null, List.of(one));
            expectBusiness(issues.issue(missing).contextWrite(ctx), 400);
            assertEquals(source, issues.issue(request).contextWrite(ctx).block(WAIT).businessType());
        }
        assertBalance(data, data.origin(), data.material(), 0);
        assertEquals(0, issues.queryMaterials(data.project(), data.origin(), null, null, 0, 20)
                .contextWrite(ctx).block(WAIT).getTotal());
    }

    @Test
    void jsonDocumentResponsesExposeProjectAndPeopleSnapshotsToTheLedger() {
        var data = setup("http-warehouse");
        create(data, IN, data.origin(), null, null, null, line(data.material(), 8));
        var http = WebTestClient.bindToController(new WarehouseDocumentController(read, documents))
                .webFilter((exchange, chain) -> chain.filter(exchange).contextWrite(access(data.project())))
                .build();
        var input = request(data, data.origin(), null, null, null, line(data.material(), 2));
        http.post().uri("/property/warehouse/documents/OUT").bodyValue(input).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.id").isNotEmpty()
                .jsonPath("$.projectId").isEqualTo(data.project())
                .jsonPath("$.departmentName").isEqualTo("项目部门")
                .jsonPath("$.recipientName").isEqualTo("项目员工")
                .jsonPath("$.lines[0].materialCode").value(org.hamcrest.Matchers.startsWith("WL-"));
        http.get().uri("/property/warehouse/documents/OUT?projectId=" + data.project()).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.data[0].departmentName").isEqualTo("项目部门");
        http.get().uri(builder -> builder.path("/property/warehouse/documents/OUT")
                        .queryParam("departmentName", "项目").queryParam("warehouseName", "W1").build()).exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.total").isEqualTo(1);
        http.get().uri(builder -> builder.path("/property/warehouse/documents/OUT")
                        .queryParam("warehouseName", "项目").build()).exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.total").isEqualTo(0);
    }

    @Test
    void outboundWithoutDepartmentPostsStockForTheSelectedRecipient() {
        var data = setup("outbound-no-dept");
        create(data, IN, data.origin(), null, null, null, line(data.material(), 8));
        var http = WebTestClient.bindToController(new WarehouseDocumentController(read, documents))
                .webFilter((exchange, chain) -> chain.filter(exchange).contextWrite(access(data.project())))
                .build();
        http.post().uri("/property/warehouse/documents/OUT")
                .bodyValue(Map.of("projectId", data.project(), "warehouseId", data.origin(),
                        "handlerId", EMPLOYEE, "recipientId", EMPLOYEE, "remark", "维修",
                        "lines", List.of(line(data.material(), 2))))
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.status").isEqualTo("COMPLETED")
                .jsonPath("$.departmentId").doesNotExist()
                .jsonPath("$.businessType").isEqualTo("MANUAL")
                .jsonPath("$.businessNo").doesNotExist()
                .jsonPath("$.recipientId").isEqualTo(EMPLOYEE)
                .jsonPath("$.handlerId").isEqualTo(EMPLOYEE);
        assertBalance(data, data.origin(), data.material(), 6);
    }

    @Test
    void repeatedClientRequestReturnsTheOriginalDocumentWithoutPostingTwice() {
        var data = setup("idempotent");
        var token = "1f38fde3-e972-4524-ac24-e87011734385";
        var input = new Create(data.project(), data.origin(), null, null, EMPLOYEE, null, null,
                List.of(line(data.material(), 4)), token, null, null, null, null);
        var first = documents.create(IN, input).contextWrite(access(data.project())).block(WAIT);
        var second = documents.create(IN, input).contextWrite(access(data.project())).block(WAIT);
        assertEquals(first.document().getId(), second.document().getId());
        assertBalance(data, data.origin(), data.material(), 4);
        var conflicting = new Create(data.project(), data.origin(), null, null, EMPLOYEE, null, null,
                List.of(line(data.material(), 5)), token, null, null, null, null);
        expectBusiness(documents.create(IN, conflicting).contextWrite(access(data.project())), 409);
    }

    @Test
    void outboundRejectsPeopleAndOrganizationsOutsideTheProject() {
        var data = setup("outbound-people");
        create(data, IN, data.origin(), null, null, null, line(data.material(), 10));
        var wrongDepartment = new Create(data.project(), data.origin(), null, null, EMPLOYEE, null, "使用",
                List.of(line(data.material(), 3)), null, "other-department", EMPLOYEE, null, null);
        var wrongPerson = new Create(data.project(), data.origin(), null, null, EMPLOYEE, null, "使用",
                List.of(line(data.material(), 3)), null, null, "unrelated", null, null);
        StepVerifier.create(documents.create(OUT, wrongDepartment).contextWrite(access(data.project())))
                .expectError(AccessDenyException.class).verify(WAIT);
        StepVerifier.create(documents.create(OUT, wrongPerson).contextWrite(access(data.project())))
                .expectError(AccessDenyException.class).verify(WAIT);
        assertBalance(data, data.origin(), data.material(), 10);
    }

    @Test
    void readableProjectDoesNotAutomaticallyGrantInventoryWrite() {
        var data = setup("readonly");
        var input = request(data, data.origin(), null, null, null, line(data.material(), 1));
        var readOnly = access(data.project()).put("readOnly", true);
        StepVerifier.create(documents.create(IN, input).contextWrite(readOnly))
                .expectError(AccessDenyException.class).verify(WAIT);
        assertEquals(0, inventory.queryStocks(query(data.project())).contextWrite(readOnly).block(WAIT).getTotal());
    }

    @Test
    void inboundOutboundRestockPurchaseAndReturnPostTheExpectedMovements() {
        var data = setup("movements");
        assertEquals("COMPLETED", create(data, IN, data.origin(), null, null, null, line(data.material(), 10)).document().getStatus());
        var out = create(data, OUT, data.origin(), null, null, null, line(data.material(), 4));
        assertEquals("COMPLETED", out.document().getStatus());
        assertEquals("项目部门", out.document().getDepartmentName());
        assertEquals("项目员工", out.document().getRecipientName());
        assertEquals("项目员工", out.document().getOperatorName());
        expectBusiness(documents.create(RESTOCK, request(data, data.target(), null, null, out.document().getId(),
                line(data.material(), 3))).contextWrite(access(data.project())), 400);
        var restock = create(data, RESTOCK, null, null, null, out.document().getId(), line(data.material(), 3));
        assertEquals("PENDING", restock.document().getStatus());
        assertEquals("项目部门", restock.document().getDepartmentName());
        assertEquals(out.document().getNumber(), restock.document().getSourceDocumentNo());
        assertBalance(data, data.origin(), data.material(), 6);
        expectBusiness(documents.complete(restock.document().getId(),
                new Complete(restock.document().getVersion(), data.target(), EMPLOYEE, null))
                .contextWrite(access(data.project())), 400);
        assertBalance(data, data.target(), data.material(), 0);
        complete(data, restock, data.origin(), null);
        expectBusiness(documents.create(RESTOCK, request(data, null, null, null, out.document().getId(),
                line(data.material(), 2))).contextWrite(access(data.project())), 409);

        var purchase = create(data, PURCHASE, null, null, data.supplier(), null, line(data.material(), 5));
        assertEquals("PENDING", purchase.document().getStatus());
        assertEquals("2026-12-10", purchase.document().getBusinessDate());
        var received = complete(data, purchase, data.origin(), null);
        var supplier = masters.query("SUPPLIER", data.project(), null, null, 0, 10)
                .contextWrite(access(data.project())).block(WAIT).getData().get(0);
        assertEquals(received.document().getCompletedAt(), supplier.getLastSupplyAt());
        var returned = create(data, RETURN, data.origin(), null, data.supplier(), purchase.document().getId(),
                line(data.material(), 2));
        complete(data, returned, null, null);
        assertBalance(data, data.origin(), data.material(), 12);
        assertEquals(List.of("IN", "OUT", "PURCHASE", "RESTOCK", "RETURN"), inventory.queryMovements(query(data.project()))
                .contextWrite(access(data.project())).block(WAIT).getData().stream().map(row -> row.getKind()).sorted().toList());
    }

    @Test
    void transferCompletionIsExactlyOnceAndRejectDoesNotMoveStock() {
        var data = setup("transfers");
        create(data, IN, data.origin(), null, null, null, line(data.material(), 10));
        var rejected = create(data, TRANSFER, data.origin(), data.target(), null, null, line(data.material(), 3));
        var decision = documents.reject(rejected.document().getId(), new Reject(rejected.document().getVersion(), "库存已调整"))
                .contextWrite(access(data.project())).block(WAIT);
        assertEquals("REJECTED", decision.document().getStatus());
        assertEquals("库存已调整", decision.document().getRejectionReason());
        assertBalance(data, data.origin(), data.material(), 10);
        assertBalance(data, data.target(), data.material(), 0);

        var transfer = create(data, TRANSFER, data.origin(), data.target(), null, null, line(data.material(), 6));
        assertEquals("项目员工", transfer.document().getApplicantName());
        var command = new Complete(transfer.document().getVersion(), null, EMPLOYEE, null);
        var results = Mono.zip(
                documents.complete(transfer.document().getId(), command).contextWrite(access(data.project())).materialize(),
                documents.complete(transfer.document().getId(), command).contextWrite(access(data.project())).materialize())
                .block(WAIT);
        var outcomes = List.of(results.getT1(), results.getT2());
        var completed = outcomes.stream().filter(result -> result.isOnNext()).toList();
        var denied = outcomes.stream().filter(result -> result.isOnError()).toList();
        assertEquals(1, completed.size());
        assertEquals("COMPLETED", completed.get(0).get().document().getStatus());
        assertEquals(1, denied.size());
        assertEquals(409, assertInstanceOf(BusinessException.class, denied.get(0).getThrowable()).getStatus());
        assertBalance(data, data.origin(), data.material(), 4);
        assertBalance(data, data.target(), data.material(), 6);
        assertEquals(2, inventory.queryMovements(new WarehouseListQuery(data.project(), null, null,
                null, "TRANSFER", null, null, 0, 10)).contextWrite(access(data.project())).block(WAIT).getTotal());
        expectBusiness(masters.delete("WAREHOUSE", data.target(), 1).contextWrite(access(data.project())), 409);
    }

    @Test
    void countsDetectChangedStockAndFailedOutboundRollsBackPartialStockMovements() {
        var data = setup("counts");
        create(data, IN, data.origin(), null, null, null, line(data.material(), 10));
        var pending = create(data, COUNT, data.origin(), null, null, null);
        assertEquals(0, pending.lines().get(0).getExpectedQuantity().compareTo(BigDecimal.TEN));
        create(data, IN, data.origin(), null, null, null, line(data.material(), 1));
        expectBusiness(documents.complete(pending.document().getId(), new Complete(0, null, EMPLOYEE,
                List.of(line(data.material(), 9)))).contextWrite(access(data.project())), 409);
        assertEquals("PENDING", read.detail(pending.document().getId()).contextWrite(access(data.project())).block(WAIT)
                .document().getStatus());

        var fresh = create(data, COUNT, data.origin(), null, null, null);
        complete(data, fresh, null, List.of(line(data.material(), 9)));
        assertBalance(data, data.origin(), data.material(), 9);
        expectBusiness(documents.create(OUT, request(data, data.origin(), null, null, null,
                line(data.material(), 4), line(data.emptyMaterial(), 1))).contextWrite(access(data.project())), 409);
        assertBalance(data, data.origin(), data.material(), 9);
        assertTrue(read.query(OUT, query(data.project())).contextWrite(access(data.project())).block(WAIT).getData().isEmpty());
        assertEquals(3, inventory.queryMovements(query(data.project())).contextWrite(access(data.project())).block(WAIT).getTotal());
    }

    @Test
    void concurrentOutboundDocumentsCannotConsumeTheSameInventory() {
        var data = setup("stock-locks");
        create(data, IN, data.origin(), null, null, null, line(data.material(), 10));
        var request = request(data, data.origin(), null, null, null, line(data.material(), 6));
        var results = Mono.zip(
                documents.create(OUT, request).contextWrite(access(data.project())).materialize(),
                documents.create(OUT, request).contextWrite(access(data.project())).materialize()).block(WAIT);
        var outcomes = List.of(results.getT1(), results.getT2());
        assertEquals(1, outcomes.stream().filter(result -> result.isOnNext()).count());
        var denied = outcomes.stream().filter(result -> result.isOnError()).toList();
        assertEquals(1, denied.size());
        assertEquals(409, assertInstanceOf(BusinessException.class, denied.get(0).getThrowable()).getStatus());
        assertBalance(data, data.origin(), data.material(), 4);
        assertEquals(1, read.query(OUT, query(data.project())).contextWrite(access(data.project())).block(WAIT).getTotal());
    }

    @Test
    void stockSearchAppliesStatusAndCategoryBeforePagination() {
        var data = setup("stock-status");
        String category = master(data.project(), "CATEGORY", "STATUS", null);
        String normal = master(data.project(), "MATERIAL", "NORMAL", category, 5);
        String low = master(data.project(), "MATERIAL", "LOW", category, 5);
        String empty = master(data.project(), "MATERIAL", "EMPTY", category, 5);
        create(data, IN, data.origin(), null, null, null, line(normal, 5), line(low, 4), line(empty, 1), line(data.material(), 1));
        create(data, OUT, data.origin(), null, null, null, line(empty, 1));

        assertEquals(List.of(normal), stockStatus(data, category, "normalStock"));
        assertEquals(List.of(low), stockStatus(data, category, "lowStock"));
        assertEquals(List.of(low), stockStatus(data, category, "lowStock", "W1"));
        assertEquals(List.of(low), stockStatus(data, category, "lowStock", "500"));
        assertEquals(List.of(empty), stockStatus(data, category, "outOfStock"));
        assertEquals(List.of(), stockStatus(data, category, "lowStock", "NORMAL"));
        var byColumns = inventory.queryStocks(new WarehouseListQuery(data.project(), null, null, null, "lowStock",
                category, null, 0, 1, Map.of("warehouseName", "W1", "materialName", "LOW", "spec", "500")))
                .contextWrite(access(data.project())).block(WAIT);
        assertEquals(List.of(low), byColumns.getData().stream().map(WarehouseInventory.StockRow::materialId).toList());
        var wrongColumn = inventory.queryStocks(new WarehouseListQuery(data.project(), null, null, null, null,
                category, null, 0, 1, Map.of("materialName", "W1")))
                .contextWrite(access(data.project())).block(WAIT);
        assertEquals(0, wrongColumn.getTotal());

        var update = new Input(data.project(), "LOW", true, category, null, null, null, null,
                null, null, "500 mL", "瓶", BigDecimal.valueOf(4), null, null, 1, null);
        masters.update("MATERIAL", low, update).contextWrite(access(data.project())).block(WAIT);
        assertEquals(List.of(), stockStatus(data, category, "lowStock"));
    }

    @Test
    void projectAuthorizationAppliesBeforeListingReadingAndChangingDocuments() {
        var data = setup("origin-project");
        var transfer = create(data, TRANSFER, data.origin(), data.target(), null, null, line(data.material(), 1));
        var foreign = access("unrelated-project");
        assertTrue(read.query(TRANSFER, query(null)).contextWrite(foreign).block(WAIT).getData().isEmpty());
        StepVerifier.create(read.detail(transfer.document().getId()).contextWrite(foreign))
                .expectError(AccessDenyException.class).verify(WAIT);
        StepVerifier.create(documents.reject(transfer.document().getId(), new Reject(0, "跨项目")).contextWrite(foreign))
                .expectError(AccessDenyException.class).verify(WAIT);
        assertEquals("PENDING", read.detail(transfer.document().getId()).contextWrite(access(data.project())).block(WAIT)
                .document().getStatus());
    }

    private Setup setup(String project) {
        String category = master(project, "CATEGORY", "C", null);
        return new Setup(project, master(project, "WAREHOUSE", "W1", null), master(project, "WAREHOUSE", "W2", null),
                master(project, "SUPPLIER", "S", null), master(project, "MATERIAL", "M1", category),
                master(project, "MATERIAL", "M2", category));
    }

    private String master(String project, String kind, String code, String category) {
        return master(project, kind, code, category, 0);
    }

    private String master(String project, String kind, String code, String category, int safetyQuantity) {
        var request = new Input(project, code, true, category, "清洁用品", "联系人", "023-12345678",
                null, EMPLOYEE, null, "500 mL", "瓶", BigDecimal.valueOf(safetyQuantity), null, null, null, null);
        return masters.create(kind, request).contextWrite(access(project)).block(WAIT).getId();
    }

    private List<String> stockStatus(Setup data, String category, String status) {
        return stockStatus(data, category, status, null);
    }

    private List<String> stockStatus(Setup data, String category, String status, String keyword) {
        var query = new WarehouseListQuery(data.project(), keyword, data.origin(), null, status, category, null, 0, 1);
        var page = inventory.queryStocks(query).contextWrite(access(data.project())).block(WAIT);
        assertEquals(page.getData().size(), page.getTotal());
        return page.getData().stream().map(WarehouseInventory.StockRow::materialId).toList();
    }

    private Detail create(Setup data, WarehouseKind kind, String warehouse, String target, String supplier,
                          String source, LineInput... items) {
        return documents.create(kind, request(data, warehouse, target, supplier, source, items))
                .contextWrite(access(data.project())).block(WAIT);
    }

    private Detail complete(Setup data, Detail detail, String warehouse, List<LineInput> items) {
        return documents.complete(detail.document().getId(), new Complete(detail.document().getVersion(), warehouse, EMPLOYEE, items))
                .contextWrite(access(data.project())).block(WAIT);
    }

    private void assertBalance(Setup data, String warehouse, String material, int quantity) {
        assertEquals(0, inventory.quantity(data.project(), warehouse, material).block(WAIT).compareTo(BigDecimal.valueOf(quantity)));
    }

    private static Create request(Setup data, String warehouse, String target, String supplier, String source, LineInput... items) {
        return new Create(data.project(), warehouse == null ? data.origin() : warehouse, target, supplier,
                EMPLOYEE, source, "作业说明", List.of(items), null, "department", EMPLOYEE, EMPLOYEE, "2026-12-10");
    }

    private static Context access(String project) {
        var user = new SimpleUser();
        user.setId(EMPLOYEE);
        user.setName("项目员工");
        var auth = new SimpleAuthentication();
        auth.setUser(user);
        return Context.of(Authentication.class, auth, "projects", List.of(project));
    }

    private static WarehouseListQuery query(String project) {
        return new WarehouseListQuery(project, null, null, null, null, null, null, 0, 10);
    }

    private static LineInput line(String material, int quantity) {
        return new LineInput(material, BigDecimal.valueOf(quantity), null);
    }

    private static void expectBusiness(Mono<?> task, int status) {
        StepVerifier.create(task).expectErrorMatches(error -> error instanceof BusinessException business
                && business.getStatus() == status).verify(WAIT);
    }

    private record Setup(String project, String origin, String target, String supplier, String material, String emptyMaterial) {
    }
}
