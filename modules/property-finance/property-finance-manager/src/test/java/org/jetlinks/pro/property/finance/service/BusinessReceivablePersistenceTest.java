package org.jetlinks.pro.property.finance.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.util.*;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.property.finance.business.BusinessReceivables.*;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.standard.*;
import org.jetlinks.pro.property.finance.web.*;
import org.jetlinks.pro.tenant.holder.TenantHolder;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.test.context.*;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@SpringBootTest(classes = BusinessReceivablePersistenceTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class BusinessReceivablePersistenceTest {
    @Configuration
    @Import({FundsPersistenceTest.Config.class, BusinessChargeRules.class, BusinessReceivableService.class, BillingJobProperties.class})
    static class Config {}

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        HouseSettingPersistenceTest.database(registry);
    }

    @BeforeAll
    static void messages() {
        CollectionImportPersistenceTest.messages();
    }

    @Autowired BusinessReceivableService service;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean FinanceScope scope;
    @Autowired StandardService standardService;
    @Autowired ProjectSubjectService subjectService;
    @Autowired ReactiveRepository<StandardEntity, String> standards;
    @Autowired ReactiveRepository<ProjectSubjectEntity, String> issued;
    @Autowired ReactiveRepository<SubjectEntity, String> subjects;
    @Autowired ReactiveRepository<ReceivableEntity, String> bills;
    @Autowired ReactiveRepository<ReceivableLogEntity, String> logs;
    @Autowired CashierConfiguration configuration;
    @Autowired HouseArchiveSource archive;
    WebTestClient client;
    HouseSettingPersistenceTest fixture;
    String base;
    String path;
    Input input;

    @BeforeEach
    void setup() {
        doReturn(TenantHolder.currentId().defaultIfEmpty("tenant-a")).when(scope).currentTenant();
        fixture = new HouseSettingPersistenceTest();
        fixture.archive = archive;
        fixture.standards = standards;
        fixture.subjects = issued;
        fixture.subjectRows = subjects;
        fixture.setup();
        subjects.createUpdate().set("projectId", fixture.project).set("builtinCode", "REPAIR_SERVICE")
                .where("id", fixture.subjectId).execute().block();
        var company = new FinanceCompanyEntity();
        company.setId("company");
        when(configuration.balanceCompany(anyString(), anyString(), anyBoolean())).thenReturn(Mono.just(company));
        standards.createUpdate().set("billingMethod", "CUSTOM").set("settlementMethod", "ONCE")
                .set("formulaExpression", "${STANDARD_PRICE}*${WORKLOAD}")
                .set("formulaDisplay", "[收费标准_单价]*[工程量数值]")
                .set("price", new BigDecimal("100"))
                .set("variablesSnapshotJson", StandardSnapshots.variables(
                        VariableDefinition.presets("STANDARD_PRICE", "WORKLOAD")))
                .where("id", fixture.standardId).execute().block();
        client = WebTestClient.bindToController(
                        new BusinessReceivableController(service, new BillingJobProperties()),
                        new StandardController(standardService, mock(FormulaVariableService.class)),
                        new ProjectSubjectController(subjectService, mock(ProjectFeeInitializer.class), mock(TaxItemService.class), mock(ProjectCompanyService.class)))
                .controllerAdvice(new TaxItemPersistenceTest.HttpErrors())
                .webFilter((exchange, chain) -> chain.filter(exchange)
                        .contextWrite(TenantHolder.makeCurrent("tenant-a")).contextWrite(fixture.allowed()))
                .build();
        base = "/property/finance/projects/" + fixture.project;
        path = base + "/business-receivables";
        input = new Input("room", "customer", fixture.standardId, Map.of("WORKLOAD", BigDecimal.valueOf(2)),
                new BigDecimal("30.00"));
    }

    Preview preview() {
        return client.post().uri(path + "/_preview").bodyValue(input).exchange().expectStatus().isOk()
                .expectBody(Preview.class).returnResult().getResponseBody();
    }

    Submission request(String id, String token) {
        return new Submission("REPAIR", "work", "BX001", id, input.spaceId(), input.customerId(),
                input.standardId(), input.variables(), input.materialAmount(), token, "维修");
    }

    Bill create(Submission request) {
        return client.post().uri(path).bodyValue(request).exchange().expectStatus().isOk()
                .expectBody(Bill.class).returnResult().getResponseBody();
    }

    Status status(String params) {
        return client.get().uri(path + "/status?businessType=REPAIR&businessId=work" + params)
                .exchange().expectStatus().isOk().expectBody(Status.class).returnResult().getResponseBody();
    }

    @Test
    void loginTenantSurvivesPaymentAndExplicitTenantCannotSeeTheBill() {
        var today = java.time.LocalDate.now();
        var quote = service.preview(fixture.project, input, today)
                .contextWrite(fixture.allowed()).block(HouseSettingPersistenceTest.WAIT);
        var bill = service.create(fixture.project, request("default", quote.previewToken()), today)
                .contextWrite(fixture.allowed()).block(HouseSettingPersistenceTest.WAIT);
        var row = bills.findById(bill.receivableId()).block(HouseSettingPersistenceTest.WAIT);
        assertEquals("tenant-a", row.getTenantId());
        assertEquals("UNPAID", status("").payStatus());
        bills.createUpdate().set("paidAmount", new BigDecimal("230.00")).set("arrears", BigDecimal.ZERO)
                .set("tenantId", "tenant-a").where("id", bill.receivableId()).execute().block();
        var own = service.status(fixture.project, "REPAIR", "work", null)
                .contextWrite(fixture.allowed()).block(HouseSettingPersistenceTest.WAIT);
        assertEquals(bill.receivableId(), own.bills().get(0).receivableId());
        assertEquals("230.00", own.totalAmount());
        assertEquals("PAID", own.payStatus());
        assertEquals("PAID", status("&requestId=default").payStatus());
        assertEquals(bill.receivableId(), create(request("default", quote.previewToken())).receivableId());
        var other = service.status(fixture.project, "REPAIR", "work", null)
                .contextWrite(TenantHolder.makeCurrent("tenant-b")).contextWrite(fixture.allowed())
                .block(HouseSettingPersistenceTest.WAIT);
        assertEquals("NOT_BILLED", other.payStatus());
    }

    @Test
    void repairFacadeReusesTheSameReceivableAndReadsItsCurrentPaymentState() {
        var quote = service.previewRepair(fixture.project, input).contextWrite(fixture.allowed()).block(HouseSettingPersistenceTest.WAIT);
        var submission = request("repair-signed-request", quote.previewToken());
        var bill = service.createRepair(fixture.project, submission).contextWrite(fixture.allowed()).block(HouseSettingPersistenceTest.WAIT);
        var retry = service.createRepair(fixture.project, submission).contextWrite(fixture.allowed()).block(HouseSettingPersistenceTest.WAIT);
        assertEquals(bill.receivableId(), retry.receivableId());
        assertEquals(1, bills.createQuery().where("projectId", fixture.project).count().block());
        assertEquals("UNPAID", service.repairStatus(fixture.project, submission.businessId(), submission.requestId())
                .contextWrite(fixture.allowed()).block(HouseSettingPersistenceTest.WAIT).payStatus());
        bills.createUpdate().set("paidAmount", new BigDecimal(bill.amount())).set("arrears", BigDecimal.ZERO)
                .where("id", bill.receivableId()).execute().block();
        assertEquals("PAID", service.repairStatus(fixture.project, submission.businessId(), submission.requestId())
                .contextWrite(fixture.allowed()).block(HouseSettingPersistenceTest.WAIT).payStatus());
    }

    @Test
    void repairPriceListFollowsBuiltInSubjectAndBlocksUnconfirmedOrUnrelatedPrices() {
        String url = path + "/repair-price-list";
        subjects.createUpdate().set("name", "项目维修").where("id", fixture.subjectId).execute().block();
        client.get().uri(url).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.subject.name").isEqualTo("项目维修")
                .jsonPath("$.standards.length()").isEqualTo(1)
                .jsonPath("$.standards[0].standardId").isEqualTo(fixture.standardId)
                .jsonPath("$.standards[0].builtin").isEqualTo(false)
                .jsonPath("$.standards[0].selectable").isEqualTo(true)
                .jsonPath("$.standards[0].inputParams[0].code").isEqualTo("WORKLOAD");
        standards.createUpdate().set("pendingConfirmation", true).where("id", fixture.standardId).execute().block();
        client.get().uri(url).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.standards[0].selectable").isEqualTo(false)
                .jsonPath("$.standards[0].unavailableReason").isEqualTo("PENDING_CONFIRMATION");
        client.post().uri(path + "/_preview").bodyValue(input).exchange().expectStatus().isEqualTo(409);
        standards.createUpdate().set("pendingConfirmation", false).set("subjectId", "other")
                .where("id", fixture.standardId).execute().block();
        client.get().uri(url).exchange().expectStatus().isOk().expectBody().jsonPath("$.standards").isEmpty();
        client.post().uri(path + "/_preview").bodyValue(input).exchange().expectStatus().isEqualTo(409);
        subjects.createUpdate().set("builtinCode", "OTHER").where("id", fixture.subjectId).execute().block();
        client.get().uri(url).exchange().expectStatus().isEqualTo(409);
    }

    @Test
    void missingTenantCannotPreviewCreateOrQuery() {
        doReturn(Mono.empty()).when(scope).currentTenant();
        client.get().uri(path + "/repair-price-list").exchange().expectStatus().isForbidden();
        client.post().uri(path + "/_preview").bodyValue(input).exchange().expectStatus().isForbidden();
        client.post().uri(path).bodyValue(request("empty", "a".repeat(64))).exchange().expectStatus().isForbidden();
        client.get().uri(path + "/status?businessType=REPAIR&businessId=work")
                .exchange().expectStatus().isForbidden();
        assertEquals(0, bills.createQuery().where("projectId", fixture.project).count().block());
    }

    @Test
    void builtinMaterialsComeFromProjectAndAreChargedOnce() {
        for (var mode : RepairBillingMode.values()) {
            var preset = ProjectFeeDefaults.PRICES.stream().filter(p -> p.method().equals(mode.name())).findFirst().orElseThrow();
            standards.createUpdate().set("billingMethod", mode.name()).set("billingUnit", mode.unit)
                    .set("builtinTemplateId", preset.idFor(fixture.project)).set("price", new BigDecimal(preset.price()))
                    .where("id", fixture.standardId).execute().block();
            var vars = switch (mode) {
                case REPAIR_ONCE -> Map.<String, BigDecimal>of();
                case REPAIR_QUANTITY -> Map.of("REPAIR_QUANTITY", BigDecimal.valueOf(2));
                case REPAIR_HOURLY -> Map.of("REPAIR_HOURS", new BigDecimal("1.25"));
            };
            input = new Input("room", "customer", fixture.standardId, vars, null);
            var quote = preview();
            boolean hourly = mode == RepairBillingMode.REPAIR_HOURLY;
            assertEquals(hourly ? "50.00" : null, quote.price());
            assertEquals(hourly ? "62.50" : "0.00", quote.serviceAmount());
            assertEquals(hourly ? "10.00" : vars.isEmpty() ? "80.00" : "100.00", quote.materialAmount());
            var expected = hourly ? "72.50" : quote.materialAmount();
            assertEquals(expected,quote.totalAmount());
            client.get().uri(path + "/repair-price-list").exchange().expectStatus().isOk().expectBody()
                    .jsonPath("$.standards[0].materialPrice").isEqualTo(hourly ? "10.00" : vars.isEmpty() ? "80.00" : "50.00");
            var bill = create(request(mode.name(),quote.previewToken()));
            assertEquals(expected,bill.amount());
            assertEquals(expected,bills.findById(bill.receivableId()).block().getActualReceivableAmount().toPlainString());
            input = new Input("room", "customer", fixture.standardId, vars, BigDecimal.ONE);
            client.post().uri(path + "/_preview").bodyValue(input).exchange().expectStatus().isBadRequest();
        }
    }

    @Test
    void repairVariablesAreQuotedAndBilledWithOneMaterialCharge() {
        for (var mode : RepairBillingMode.values()) {
            var formula = mode.formula();
            standards.createUpdate().set("billingMethod", mode.name()).set("billingUnit", mode.unit)
                    .set("formulaExpression", formula.formulaExpression()).set("formulaDisplay", formula.formulaDisplay())
                    .set("variablesSnapshotJson", StandardSnapshots.variables(formula.variablesSnapshot()))
                    .where("id", fixture.standardId).execute().block();
            var vars = switch (mode) {
                case REPAIR_ONCE -> Map.<String, BigDecimal>of();
                case REPAIR_QUANTITY -> Map.of("REPAIR_QUANTITY", BigDecimal.valueOf(2));
                case REPAIR_HOURLY -> Map.of("REPAIR_HOURS", new BigDecimal("1.25"));
            };
            String expected = switch (mode) {
                case REPAIR_ONCE -> "100.00";
                case REPAIR_QUANTITY -> "200.00";
                case REPAIR_HOURLY -> "125.00";
            };
            input = new Input("room", "customer", fixture.standardId, vars, null);
            assertEquals(expected, preview().totalAmount());
            input = new Input("room", "customer", fixture.standardId, vars, new BigDecimal("30.25"));
            var quote = preview();
            assertEquals(expected, quote.serviceAmount());
            assertEquals("30.25", quote.materialAmount());
            assertEquals(new BigDecimal(expected).add(input.materialAmount()).toPlainString(), quote.totalAmount());
            var bill = create(request(mode.name(), quote.previewToken()));
            var stored = bills.findById(bill.receivableId()).block();
            assertEquals(quote.totalAmount(), stored.getActualReceivableAmount().toPlainString());
            assertEquals(new BigDecimal("30.25"), com.alibaba.fastjson.JSON.parseObject(stored.getSnapshotJson())
                    .getJSONObject("values").getBigDecimal("REPAIR_MATERIAL_AMOUNT"));
            if (mode == RepairBillingMode.REPAIR_QUANTITY) {
                input = new Input("room", "customer", fixture.standardId,
                        Map.of("REPAIR_QUANTITY", new BigDecimal("1.5")), null);
                client.post().uri(path + "/_preview").bodyValue(input).exchange().expectStatus().isBadRequest();
            }
        }
    }

    @Test
    void repairPriceListAndQuoteUseProjectModeAndAddMaterialsOnce() {
        client.post().uri(base + "/subjects/_query?repairOnly=true").bodyValue(Map.of())
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.total").isEqualTo(0);
        standards.createUpdate().set("billingMethod", "REPAIR_QUANTITY").set("billingUnit", "个")
                .where("id", fixture.standardId).execute().block();
        client.post().uri(base + "/subjects/_query?repairOnly=true").bodyValue(Map.of())
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.data[0].subject.id").isEqualTo(fixture.subjectId);
        client.post().uri(base + "/standards/_query?repairOnly=true&subjectId=" + fixture.subjectId)
                .bodyValue(Map.of()).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.data[0].billingUnit").isEqualTo("个")
                .jsonPath("$.data[0].inputParams[0].scale").isEqualTo(0);
        assertEquals("230.00", preview().totalAmount());
        input = new Input("room", "customer", fixture.standardId, Map.of("WORKLOAD", new BigDecimal("1.5")),
                new BigDecimal("30.00"));
        client.post().uri(path + "/_preview").bodyValue(input).exchange().expectStatus().isBadRequest();
        standards.createUpdate().set("billingMethod", "REPAIR_HOURLY").set("billingUnit", "小时")
                .where("id", fixture.standardId).execute().block();
        assertEquals("180.00", preview().totalAmount());
        standards.createUpdate().set("billingMethod", "REPAIR_ONCE").set("billingUnit", "次")
                .set("formulaExpression", "${STANDARD_PRICE}")
                .set("variablesSnapshotJson", StandardSnapshots.variables(VariableDefinition.presets("STANDARD_PRICE")))
                .where("id", fixture.standardId).execute().block();
        input = new Input("room", "customer", fixture.standardId, Map.of(), new BigDecimal("30.00"));
        assertEquals("130.00", preview().totalAmount());
        subjects.createUpdate().set("enabled", false).where("id", fixture.subjectId).execute().block();
        for (String url : List.of("/subjects/_query?repairOnly=true",
                "/standards/_query?repairOnly=true&subjectId=" + fixture.subjectId))
            client.post().uri(base + url).bodyValue(Map.of()).exchange().expectStatus().isOk().expectBody()
                    .jsonPath("$.total").isEqualTo(0);
    }

    @Test
    void selectProjectSubjectAndStandard() {
        client.post().uri(base + "/subjects/_query").bodyValue(Map.of("pageSize", 20))
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.data[0].subject.id").isEqualTo(fixture.subjectId);
        client.post().uri(base + "/standards/_query?subjectId=" + fixture.subjectId + "&effectiveStatus=EFFECTIVE")
                .bodyValue(Map.of("terms", List.of(Map.of("column", "settlementMethod", "termType", "eq", "value", "ONCE"))))
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.data[0].id").isEqualTo(fixture.standardId)
                .jsonPath("$.data[0].businessChargeSupported").isEqualTo(true)
                .jsonPath("$.data[0].inputParams[0].code").isEqualTo("WORKLOAD");
    }

    @Test
    void chargeOnceAndReadCurrentPayments() {
        var quote = preview();
        assertEquals("200.00", quote.serviceAmount());
        assertEquals("230.00", quote.totalAmount());
        assertEquals("NOT_BILLED", status("").payStatus());
        var request = request("first", quote.previewToken());
        var first = create(request);
        assertEquals("UNPAID", first.payStatus());
        assertEquals(first.receivableId(), create(request).receivableId());
        assertEquals(1, logs.createQuery().where("receivableId", first.receivableId()).count().block());
        assertEquals("link", bills.findById(first.receivableId()).block().getCustomerRelationshipId());
        bills.createUpdate().set("paidAmount", BigDecimal.TEN).set("arrears", new BigDecimal("220"))
                .where("id", first.receivableId()).execute().block();
        assertEquals("PARTIAL", status("").payStatus());
        assertEquals("10.00", create(request).paidAmount());
        bills.createUpdate().set("paidAmount", new BigDecimal("230")).set("arrears", BigDecimal.ZERO)
                .where("id", first.receivableId()).execute().block();
        assertEquals("PAID", status("").payStatus());
        var second = create(request("second", quote.previewToken()));
        assertNotEquals(first.receivableId(), second.receivableId());
        assertEquals("460.00", status("").totalAmount());
        assertEquals("PARTIAL", status("").payStatus());
        assertEquals("PAID", status("&requestId=first").payStatus());
        assertEquals("UNPAID", status("&requestId=second").payStatus());
        assertEquals("NOT_BILLED", status("&requestId=missing").payStatus());
    }

    @Test
    void fixedPriceHasNoQuantityAndOneConcurrentBillSurvives() {
        standards.createUpdate().set("formulaExpression", "${STANDARD_PRICE}")
                .set("variablesSnapshotJson", StandardSnapshots.variables(VariableDefinition.presets("STANDARD_PRICE")))
                .where("id", fixture.standardId).execute().block();
        input = new Input("room", "customer", fixture.standardId, null, null);
        var quote = preview();
        assertEquals("100.00", quote.totalAmount());
        var submission = request("double-click", quote.previewToken());
        var results = reactor.core.publisher.Flux.range(0, 3)
                .flatMap(index -> service.create(fixture.project, submission, java.time.LocalDate.now()))
                .collectList().contextWrite(TenantHolder.makeCurrent("tenant-a"))
                .contextWrite(fixture.allowed()).block(HouseSettingPersistenceTest.WAIT);
        assertEquals(3, results.size());
        assertEquals(1, results.stream().map(Bill::receivableId).distinct().count());
        assertEquals("100.00", status("").totalAmount());
        var id = results.get(0).receivableId();
        bills.createUpdate().set("writeOffAmount", new BigDecimal("100")).set("arrears", BigDecimal.ZERO)
                .where("id", id).execute().block();
        assertEquals("WRITTEN_OFF", status("").payStatus());
        bills.createUpdate().set("deleted", true).where("id", id).execute().block();
        assertEquals("NOT_BILLED", status("").payStatus());
        client.post().uri(path).bodyValue(submission).exchange().expectStatus().isEqualTo(409);
    }

    @Test
    void rejectUnrelatedCustomerAndUnsupportedStandard() {
        input = new Input("room", "other", fixture.standardId, input.variables(), null);
        client.post().uri(path + "/_preview").bodyValue(input).exchange().expectStatus().isEqualTo(409);
        input = new Input("room", "customer", fixture.standardId, input.variables(), null);
        standards.createUpdate().set("settlementMethod", "MONTHLY")
                .where("id", fixture.standardId).execute().block();
        client.post().uri(path + "/_preview").bodyValue(input).exchange().expectStatus().isEqualTo(409);
        assertEquals("NOT_BILLED", status("").payStatus());
    }

    @Test
    void rejectUnexpectedVariablesAndPriceChanges() {
        for (var variables : List.of(Map.of(), Map.of("WORKLOAD", 0), Map.of("WORKLOAD", 1, "STANDARD_PRICE", 1))) {
            client.post().uri(path + "/_preview").bodyValue(Map.of("spaceId", "room", "customerId", "customer",
                    "standardId", fixture.standardId, "variables", variables)).exchange().expectStatus().isBadRequest();
        }
        var quote = preview();
        create(request("first", quote.previewToken()));
        standards.createUpdate().set("price", BigDecimal.TEN).where("id", fixture.standardId).execute().block();
        client.post().uri(path).bodyValue(request("second", quote.previewToken())).exchange().expectStatus().isEqualTo(409);
        client.post().uri(path).bodyValue(request("first", preview().previewToken())).exchange().expectStatus().isEqualTo(409);
        assertEquals("230.00", status("").totalAmount());
    }
}
