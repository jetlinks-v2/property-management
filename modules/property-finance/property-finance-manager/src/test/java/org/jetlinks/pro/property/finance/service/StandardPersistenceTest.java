package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.InvoiceCompanyPersistenceTest.auth;
import static org.junit.jupiter.api.Assertions.*;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.crud.annotation.EnableEasyormRepository;
import org.hswebframework.web.crud.configuration.*;
import org.jetlinks.pro.property.finance.calculation.ChargeFormulaParser;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.standard.*;
import org.jetlinks.pro.property.finance.tax.TaxItemInput;
import org.jetlinks.pro.property.finance.web.StandardController;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.r2dbc.*;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.GenericContainer;

import reactor.core.publisher.*;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** 真实PG验证项目边界、并发CAS/唯一性、引用保护和快照；仅项目公开来源隔离。 */
@SpringBootTest(
        classes = StandardPersistenceTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class StandardPersistenceTest {
    static final Duration WAIT = Duration.ofSeconds(30);
    static final GenericContainer<?> DB =
            new GenericContainer<>("postgres:16-alpine")
                    .withEnv("POSTGRES_PASSWORD", "test-password")
                    .withEnv("POSTGRES_DB", "standard_test")
                    .withExposedPorts(5432);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DB.start();
        registry.add(
                "spring.r2dbc.url",
                () -> "r2dbc:postgresql://127.0.0.1:" + DB.getMappedPort(5432) + "/standard_test");
        registry.add("spring.r2dbc.username", () -> "postgres");
        registry.add("spring.r2dbc.password", () -> "test-password");
        registry.add("easyorm.dialect", () -> "postgres");
        registry.add("easyorm.default-schema", () -> "public");
    }

    @Autowired StandardService service;
    @Autowired ProjectFeeInitializer initializer;
    @Autowired CollectionStandardSource collectionSource;
    @Autowired FormulaVariableService variables;
    @Autowired TaxItemService taxes;
    @Autowired InvoiceCompanyService companies;
    @Autowired ProjectCompanyService projectCompanies;
    @Autowired ProjectSubjectService projectSubjects;
    @Autowired ReactiveRepository<SubjectEntity, String> subjects;
    @Autowired ReactiveRepository<SubjectCategoryEntity, String> categories;
    @Autowired ReactiveRepository<ProjectSubjectEntity, String> issued;
    @Autowired ReactiveRepository<FinanceProjectCompanyEntity, String> companyLinks;
    @Autowired ReactiveRepository<TaxItemEntity, String> taxRows;
    @Autowired ReactiveRepository<StandardEntity, String> standardRows;
    @Autowired ReactiveRepository<FormulaVariableEntity, String> variableRows;
    @Autowired ReactiveRepository<StandardVariableReferenceEntity, String> references;
    String projectId;
    String companyId;
    String subjectId;
    String taxId;
    String categoryId;

    @Test
    void projectDefaultsNeedNoOrganizationAndRequirePriceConfirmation() throws Exception {
        var project = UUID.randomUUID().toString();
        initializer.initializeProject(project).block(WAIT);
        assertEquals(6, categories.createQuery().where("projectId", project).count().block(WAIT));
        var own = subjects.createQuery().where("projectId", project).fetch().collectList().block(WAIT);
        assertEquals(8, own.size());
        assertTrue(own.stream().allMatch(row -> row.getOrganizationId() == null && row.getBuiltinCode() != null));
        var links = issued.createQuery().where("projectId", project).fetch().collectList().block(WAIT);
        assertEquals(8, links.size());
        assertTrue(links.stream().allMatch(row -> Boolean.FALSE.equals(row.getInvoiceEnabled())
                && row.getTaxItemId() == null && row.getCompanyId() == null));
        var query = new QueryParamEntity();
        query.setPageSize(30);
        var pending = service.query(project, query, null, null, "PENDING_CONFIRMATION", null)
                .contextWrite(auth()).block(WAIT);
        assertEquals(14, pending.getTotal());
        assertEquals(0, service.query(project, new QueryParamEntity(), null, null, "EFFECTIVE", null)
                .contextWrite(auth()).block(WAIT).getTotal());
        var rows = pending.getData();
        assertTrue(rows.stream().allMatch(StandardView::isBuiltin));
        var deposit = own.stream().filter(s -> "DECORATION_DEPOSIT".equals(s.getBuiltinCode())).findFirst().orElseThrow();
        var depositLink = links.stream().filter(l -> deposit.getId().equals(l.getSubjectId())).findFirst().orElseThrow();
        conflict(projectSubjects.delete(project, depositLink.getId(), depositLink.getVersion()), 409);
        assertFalse(issued.findById(depositLink.getId()).block(WAIT).getDeleted());
        assertEquals(6, rows.stream().filter(r -> r.getBillingMethod().startsWith("REPAIR_")).count());
        assertEquals(2, rows.stream().filter(StandardView::isTieredPricing).count());
        checkTiers(rows, "WATER", Map.of(0, "0.00", 15, "52.50", 25, "97.50", 26, "103.50"));
        checkTiers(rows, "ELECTRICITY", Map.of(0, "0.00", 200, "120.00", 400, "250.00", 401, "250.90"));
        var repair = rows.stream().filter(row -> "水龙头更换".equals(row.getStandardName())).findFirst().orElseThrow();
        var relation = links.stream().filter(row -> repair.getSubjectId().equals(row.getSubjectId())).findFirst().orElseThrow();
        assertEquals("有偿报事", categories.findById(relation.getCategoryId()).block(WAIT).getName());
        assertEquals("个", repair.getBillingUnit());
        conflict(service.delete(project, repair.getId(), repair.getVersion()), 409);
        conflict(collectionSource.current(project, repair.getId(), null), 409);
        conflict(projectSubjects.issue(new ProjectSubjectService.IssueInput(List.of(
                new ProjectSubjectService.Assignment(projectId, repair.getSubjectId(), categoryId)))), 400);
        assertEquals(0, projectSubjects.repairSubjects(project, new QueryParamEntity(), null)
                .contextWrite(auth()).block(WAIT).getTotal());
        var change = input(null, "更换厨房龙头");
        change.setSubjectId(repair.getSubjectId());
        change.setBillingMethod("REPAIR_QUANTITY");
        change.setBillingUnit("个");
        change.setVersion(repair.getVersion());
        var exported = org.jetlinks.pro.property.finance.standard.StandardWorkbook.write(rows);
        try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(exported))) {
            var sheet = workbook.getSheetAt(0);
            var record = sheet.getRow(rows.indexOf(repair) + 1);
            assertEquals("", record.getCell(5).getStringCellValue());
            assertEquals("50.00", record.getCell(19).getStringCellValue());
        }
        assertNull(repair.getPrice());
        assertEquals("50.00", repair.getMaterialPrice().toPlainString());
        change.setMaterialPrice("55");
        change.setExecuteDate(null);
        change.setCancelDate(null);
        conflict(service.update(project, repair.getId(), change), 400);
        change.setConfirmPrice(true);
        var saved = service.update(project, repair.getId(), change).contextWrite(auth()).block(WAIT);
        assertEquals("ONCE", saved.getSettlementMethod());
        assertEquals("EFFECTIVE", saved.getEffectiveStatus());
        assertTrue(saved.isBusinessChargeSupported());
        assertTrue(saved.isBuiltin());
        conflict(service.delete(project, saved.getId(), saved.getVersion()), 409);
        assertEquals(0, saved.getInputParams().get(0).scale());
        assertEquals(1, projectSubjects.repairSubjects(project, new QueryParamEntity(), null)
                .contextWrite(auth()).block(WAIT).getTotal());
        assertEquals(1, service.query(project, new QueryParamEntity(), null, null, "EFFECTIVE", null)
                .contextWrite(auth()).block(WAIT).getTotal());
        projectSubjects.editBuiltin(project, relation.getId(),
                new ProjectSubjectService.BuiltinEdit("上门维修", true, null, 0L)).contextWrite(auth()).block(WAIT);
        initializer.initializeProject(project).block(WAIT);
        var after = standardRows.findById(saved.getId()).block(WAIT);
        assertEquals("上门维修", after.getSubjectName());
        assertEquals("更换厨房龙头", after.getStandardName());
        assertEquals("55.00", after.getMaterialPrice().toPlainString());
        assertEquals(14, standardRows.createQuery().where("projectId", project).count().block(WAIT));
        assertEquals(new ProjectFeeInitializer.Result(0, 0, 0, List.of()),
                initializer.supplement(project).contextWrite(auth()).block(WAIT));
        conflict(initializer.supplement("forbidden"), 403);
        var custom = input(null, "水龙头更换");
        custom.setSubjectId(repair.getSubjectId());
        var added = service.create(project, custom).contextWrite(auth()).block(WAIT);
        assertFalse(added.isBuiltin());
        service.delete(project, added.getId(), added.getVersion()).contextWrite(auth()).block(WAIT);
        assertTrue(standardRows.findById(added.getId()).block(WAIT).getDeleted());
        var second = UUID.randomUUID().toString();
        initializer.initializeProject(second).block(WAIT);
        assertEquals(8, subjects.createQuery().where("projectId", second).count().block(WAIT));
        assertEquals(0, issued.createQuery().where("projectId", second).and("subjectId", repair.getSubjectId())
                .count().block(WAIT));
    }

    @Test
    void mappedProjectKeepsSharedSubjectAndOriginalStandardAcrossSupplements() {
        var old = service.create(projectId, input(null, "现行物业单价")).contextWrite(auth()).block(WAIT);
        var link = issued.createQuery().where("projectId", projectId).and("subjectId", subjectId).fetchOne().block(WAIT);
        issued.createUpdate().set("builtinCode", "PROPERTY_RESIDENTIAL").where("id", link.getId()).execute().block(WAIT);
        standardRows.createUpdate().set("builtinTemplateId", ProjectFeeDefaults.id(projectId, "standard", "住宅物业费"))
                .where("id", old.getId()).execute().block(WAIT);
        var result = initializer.supplement(projectId).contextWrite(auth()).block(WAIT);
        assertEquals(7, result.subjects());
        assertEquals(13, result.standards());
        assertTrue(result.conflicts().isEmpty());
        var row = projectSubjects.detail(projectId, link.getId()).contextWrite(auth()).block(WAIT);
        assertEquals("PROPERTY_RESIDENTIAL", row.subject().getBuiltinCode());
        assertNull(subjects.findById(subjectId).block(WAIT).getBuiltinCode());
        assertEquals("PROPERTY_RESIDENTIAL", collectionSource.issuedSubject(projectId, subjectId, false).block(WAIT).getBuiltinCode());
        assertEquals(List.of(subjectId), collectionSource.issuedSubjects(projectId)
                .filter(s -> "PROPERTY_RESIDENTIAL".equals(s.getBuiltinCode())).map(SubjectEntity::getId).collectList().block(WAIT));
        conflict(projectSubjects.delete(projectId, link.getId(), link.getVersion()), 409);
        var edit = input(null, "新名称");
        edit.setVersion(old.getVersion());
        var updated = service.update(projectId, old.getId(), edit).contextWrite(auth()).block(WAIT);
        assertTrue(updated.isBuiltin());
        assertEquals(old.getId(), updated.getId());
        conflict(service.delete(projectId, old.getId(), updated.getVersion()), 409);
        assertEquals(new ProjectFeeInitializer.Result(0, 0, 0, List.of()),
                initializer.supplement(projectId).contextWrite(auth()).block(WAIT));
    }

    private void checkTiers(List<StandardView> rows, String method, Map<Integer, String> expected) {
        var summary = rows.stream().filter(row -> method.equals(row.getBillingMethod())).findFirst().orElseThrow();
        var standard = standardRows.findById(summary.getId()).block(WAIT);
        var usage = method + "_USAGE";
        var formula = new ChargeFormulaParser().parse(standard.getFormulaExpression(), Set.of("STANDARD_PRICE", usage));
        var evaluator = new org.jetlinks.pro.property.finance.calculation.ChargeFormulaEvaluator();
        expected.forEach((quantity, amount) -> assertEquals(new BigDecimal(amount),
                evaluator.evaluate(formula, Map.of("STANDARD_PRICE", standard.getPrice(), usage, BigDecimal.valueOf(quantity)),
                        2, java.math.RoundingMode.HALF_UP)));
    }

    @BeforeEach
    void setup() {
        projectId = "p-" + UUID.randomUUID();
        companyId =
                companies
                        .create(
                                InvoiceCompanyPersistenceTest.input(
                                        "T" + UUID.randomUUID().toString().replace("-", "")))
                        .contextWrite(auth())
                        .block(WAIT)
                        .company()
                        .getId();
        projectCompanies.bind(projectId, companyId).contextWrite(auth()).block(WAIT);
        var category = new SubjectCategoryEntity();
        category.setId(UUID.randomUUID().toString());
        category.setName("目录");
        category.setProjectId(projectId);
        category.setNameKey(category.getId());
        category.setParentId("");
        category.setSortIndex(0);
        initialize(category);
        categories.insert(category).block(WAIT);
        categoryId = category.getId();
        var subject = new SubjectEntity();
        subject.setId(UUID.randomUUID().toString());
        subject.setCode("KM" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        subject.setName("科目");
        subject.setNameKey(subject.getId());
        subject.setFeeType("1");
        subject.setArrearsConfigId("fixture-arrears");
        subject.setEnabled(true);
        subject.setOrganizationId("a");
        initialize(subject);
        subjects.insert(subject).block(WAIT);
        subjectId = subject.getId();
        projectSubjects
                .issue(new ProjectSubjectService.IssueInput(List.of(new ProjectSubjectService.Assignment(projectId, subjectId, categoryId))))
                .contextWrite(auth())
                .block(WAIT);
        var tax = new TaxItemInput();
        tax.setCompanyId(companyId);
        tax.setGoodsName("物业服务");
        tax.setGoodsCode("301");
        tax.setClassificationName("服务");
        tax.setTaxRate(new BigDecimal("0.06"));
        taxId = taxes.create("project-a", tax).contextWrite(auth()).block(WAIT).getId();
        var relation = projectSubjects.query(projectId, new QueryParamEntity(), null).contextWrite(auth()).block(WAIT)
                .getData().get(0).relation();
        projectSubjects.configure(projectId, new ProjectSubjectService.TaxBinding(
                List.of(new SubjectService.VersionedId(relation.getId(), relation.getVersion())),
                true, companyId, taxId)).contextWrite(auth()).block(WAIT);
        var configured = projectSubjects.detail(projectId, relation.getId()).contextWrite(auth()).block(WAIT);
        assertEquals(taxId, configured.relation().getTaxItemId());
        assertEquals(companyId, configured.relation().getCompanyId());
    }

    @Test
    void optionsFollowRequestLocaleAfterDatabaseSchedulerSwitch() {
        var messages = new org.springframework.context.support.ResourceBundleMessageSource();
        messages.setBasename("i18n/property-finance-manager/messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        org.hswebframework.web.i18n.MessageSourceInitializer.init(messages);
        for (var locale : List.of(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE)) {
            boolean chinese = locale.getLanguage().equals("zh");
            StepVerifier.create(service.options(projectId)
                            .subscribeOn(reactor.core.scheduler.Schedulers.parallel())
                            .contextWrite(auth().put(Locale.class, locale)))
                    .assertNext(options -> {
                        assertOptionText(options, "billingMethods", "AREA", chinese ? "面积" : "Area");
                        assertOptionText(options, "billingMethods", "WATER", chinese ? "用水量" : "Water usage");
                        assertOptionText(options, "billingMethods", "ELECTRICITY", chinese ? "用电量" : "Electricity usage");
                        assertOptionText(options, "billingMethods", "GAS", chinese ? "用气量" : "Gas usage");
                        assertOptionText(options, "chargeRoundTypes", 2, chinese ? "分" : "Two decimal places");
                        assertOptionText(options, "mantissas", 0, chinese ? "四舍五入" : "Half up");
                        assertOptionText(options, "settlementMethods", "MONTHLY", chinese ? "按月" : "Monthly");
                        var option = (Map<?, ?>) ((List<?>) options.get("subjects")).get(0);
                        assertEquals(subjectId, option.get("id"));
                        assertEquals(categoryId, option.get("categoryId"));
                    }).verifyComplete();
        }
    }

    private static void assertOptionText(Map<String, Object> options, String group, Object value, String text) {
        var rows = (List<Map<String, Object>>) options.get(group);
        assertEquals(text, rows.stream().filter(row -> value.equals(row.get("value")))
                .findFirst().orElseThrow().get("text"), group + "/" + value);
    }

    @Test
    void saveFreezesTaxVariablesAndLargePriceWithoutRemoteSyncGate() {
        var variable =
                variables
                        .create(
                                projectId,
                                new VariableInput("FLOOR_FACTOR", "楼层系数", null, null, true, null))
                        .contextWrite(auth())
                        .block(WAIT);
        var input = input("S1", "快照");
        input.setPrice("999999999999999999.99");
        input.setFormulaExpression("${STANDARD_PRICE}*${FLOOR_FACTOR}");
        input.setFormulaDisplay("[费用_金额]=[收费标准_单价]*[楼层系数]");
        var saved = service.create(projectId, input).contextWrite(auth()).block(WAIT);
        assertEquals("999999999999999999.99", saved.getPrice().toPlainString());
        variables
                .update(
                        projectId,
                        variable.id(),
                        new VariableInput("FLOOR_FACTOR", "新名称", null, 100, false, 0L))
                .contextWrite(auth())
                .block(WAIT);
        taxRows.createUpdate().set("goodsName", "已修改税目").where("id", taxId).execute().block(WAIT);
        var detail = service.detail(projectId, saved.getId()).contextWrite(auth()).block(WAIT);
        assertEquals(
                "楼层系数",
                detail.getVariablesSnapshot().stream()
                        .filter(v -> v.variableCode().equals("FLOOR_FACTOR"))
                        .findFirst()
                        .orElseThrow()
                        .variableName());
        input.setVersion(0L);
        conflict(service.update(projectId, saved.getId(), input), 400);
        conflict(variables.delete(projectId, variable.id(), 1L), 409);
        assertEquals(
                1, references.createQuery().where("standardId", saved.getId()).count().block(WAIT));
    }

    @Test
    void dedicatedVariablesAreReservedAndSelectableAcrossBillingMethods() {
        var rows = variables.list(projectId).contextWrite(auth()).collectList().block(WAIT);
        var options = (List<VariableDefinition>) service.options(projectId).contextWrite(auth()).block(WAIT).get("variables");
        var codes = List.of("PARKING_MONTHS", "PARKING_MINUTES", "SHARED_TOTAL_AMOUNT", "SHARED_USAGE",
                "SHARED_HOUSE_AREA", "SHARED_TOTAL_AREA", "SHARED_FIXED_PRICE", "SHARED_AMOUNT",
                "REPAIR_QUANTITY", "REPAIR_HOURS", "REPAIR_MATERIAL_AMOUNT");
        for (var code : codes) {
            var matches = rows.stream().filter(v -> code.equals(v.variableCode())).toList();
            assertEquals(1, matches.size());
            var definition = matches.get(0);
            assertEquals("SYSTEM", definition.scopeType());
            assertTrue(definition.enabled());
            assertEquals(code.substring(0, code.indexOf('_')), definition.getApplicability().name());
            assertTrue(options.contains(definition));
            conflict(variables.create(projectId, new VariableInput(code, "重复编码", null, 0, true, null)), 400);
            conflict(variables.create(projectId, new VariableInput("DUPLICATE", definition.variableName(), null, 0, true, null)), 400);
            String operator = "REPAIR_MATERIAL_AMOUNT".equals(code) ? "+" : "*";
            var expression = "${STANDARD_PRICE}" + operator + "${" + code + "}";
            var display = "[费用_金额]=[收费标准_单价]" + operator + "[" + definition.variableName() + "]";
            var checked = service.validateFormula(projectId, expression, display).contextWrite(auth()).block(WAIT);
            assertTrue(checked.variablesSnapshot().contains(definition));
            for (String method : List.of("AREA", "CUSTOM")) {
                var standard = input(method + codes.indexOf(code), method + definition.variableName());
                standard.setBillingMethod(method);
                standard.setFormulaExpression(expression);
                standard.setFormulaDisplay(display);
                var saved = service.create(projectId, standard).contextWrite(auth()).block(WAIT);
                var detail = service.editDetail(projectId, saved.getId()).contextWrite(auth()).block(WAIT);
                assertEquals(expression, detail.getFormulaExpression());
                assertTrue(detail.getVariablesSnapshot().stream().anyMatch(v -> code.equals(v.variableCode())));
            }
        }
    }

    @Test
    void parkingStandardsKeepTheirPresetFormulaAndPrice() {
        for (String method : List.of("PARKING_MONTHLY", "PARKING_OWNED", "PARKING_TEMPORARY")) {
            var input = input("P1", method);
            input.setBillingMethod(method);
            input.setPrice("80.00");
            var saved = service.create(projectId, input).contextWrite(auth()).block(WAIT);
            var detail = service.editDetail(projectId, saved.getId()).contextWrite(auth()).block(WAIT);
            assertEquals(method.equals("PARKING_MONTHLY") ? "MONTHLY" : "ONCE", detail.getSettlementMethod());
            var expression = switch (method) {
                case "PARKING_MONTHLY" -> "${STANDARD_PRICE}*${PARKING_MONTHS}";
                case "PARKING_TEMPORARY" -> "${STANDARD_PRICE}*${PARKING_MINUTES}/60";
                default -> "${STANDARD_PRICE}";
            };
            assertEquals(expression, detail.getFormulaExpression());
            assertEquals(method.equals("PARKING_MONTHLY"), detail.getVariablesSnapshot().stream()
                    .anyMatch(v -> v.variableCode().equals("PARKING_MONTHS")));
            assertEquals(method.equals("PARKING_TEMPORARY"), detail.getVariablesSnapshot().stream()
                    .anyMatch(v -> v.variableCode().equals("PARKING_MINUTES")));
        }
    }

    @Test
    void builtinMeterStandardsSaveAndReopenWithoutProjectVariables() {
        var input = input("W1", "阶梯水费");
        input.setBillingMethod("WATER"); input.setSettlementMethod("MONTHLY"); input.setPrice("3.00");
        input.setFormulaExpression("TIERED(${STANDARD_PRICE}*${WATER_USAGE},10,4,20,5)*0.9+2");
        input.setFormulaDisplay("[费用_金额]=阶梯累加([收费标准_单价]*[用水量],10,4,20,5)*0.9+2");
        var saved = service.create(projectId,input).contextWrite(auth()).block(WAIT);
        var detail = service.editDetail(projectId,saved.getId()).contextWrite(auth()).block(WAIT);
        assertEquals(input.getFormulaExpression(),detail.getFormulaExpression());
        assertTrue(detail.getVariablesSnapshot().stream().anyMatch(v -> v.variableCode().equals("WATER_USAGE") && v.scopeType().equals("SYSTEM")));
        StepVerifier.create(variables.create(projectId,new VariableInput("WATER_USAGE","伪造用水量",null,null,true,null)).contextWrite(auth()))
                .expectErrorMatches(failure -> TaxItemPersistenceTest.status(failure,400)).verify(WAIT);
        var electricity = input("E1","固定电费"); electricity.setBillingMethod("ELECTRICITY");
        electricity.setFormulaExpression("${STANDARD_PRICE}*${ELECTRICITY_USAGE}");
        electricity.setFormulaDisplay("[费用_金额]=[收费标准_单价]*[用电量]");
        var savedElectricity = service.create(projectId,electricity).contextWrite(auth()).block(WAIT);
        assertEquals("ELECTRICITY", savedElectricity.getBillingMethod());
        var gas = input("G1", "阶梯燃气费"); gas.setBillingMethod("GAS"); gas.setPrice("2.50");
        gas.setFormulaExpression("TIERED(${STANDARD_PRICE}*${GAS_USAGE},20,3.20,40,4.00)");
        gas.setFormulaDisplay("[费用_金额]=阶梯累加([收费标准_单价]*[用气量],20,3.20,40,4.00)");
        var savedGas = service.create(projectId,gas).contextWrite(auth()).block(WAIT);
        var client = WebTestClient.bindToController(new StandardController(service, variables))
                .controllerAdvice(new TaxItemPersistenceTest.HttpErrors())
                .webFilter((exchange, chain) -> chain.filter(exchange).contextWrite(auth()))
                .build();
        client.post().uri(base() + "/_query").bodyValue(new QueryParamEntity().toQuery()
                        .where("standardName", "阶梯燃气费").getParam())
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.data[0].tieredPricing").isEqualTo(true)
                .jsonPath("$.data[0].formulaDisplay").isEqualTo("[费用_金额]=阶梯累加([收费标准_单价]*[用气量])")
                .jsonPath("$.data[0].formulaExpression").doesNotHaveJsonPath()
                .jsonPath("$.data[0].price").doesNotHaveJsonPath()
                .jsonPath("$.data[0].meterTiers").doesNotHaveJsonPath();
        client.get().uri(base() + "/" + saved.getId())
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.tieredPricing").isEqualTo(true)
                .jsonPath("$.formulaDisplay").isEqualTo("[费用_金额]=阶梯累加([收费标准_单价]*[用水量])*0.9+2")
                .jsonPath("$.formulaExpression").doesNotHaveJsonPath()
                .jsonPath("$.price").doesNotHaveJsonPath()
                .jsonPath("$.meterTiers[0].upper").isEqualTo("10")
                .jsonPath("$.meterTiers[0].price").isEqualTo("3.00")
                .jsonPath("$.meterTiers[1].upper").isEqualTo("20")
                .jsonPath("$.meterTiers[1].price").isEqualTo("4")
                .jsonPath("$.meterTiers[2].upper").isEmpty()
                .jsonPath("$.meterTiers[2].price").isEqualTo("5");
        client.get().uri(base() + "/" + savedElectricity.getId())
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.tieredPricing").isEqualTo(false)
                .jsonPath("$.formulaDisplay").isEqualTo(electricity.getFormulaDisplay())
                .jsonPath("$.formulaExpression").isEqualTo(electricity.getFormulaExpression())
                .jsonPath("$.price").isEqualTo("1.23");
        client.get().uri(base() + "/" + savedGas.getId() + "/_edit")
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.formulaExpression").isEqualTo(gas.getFormulaExpression())
                .jsonPath("$.price").isEqualTo("2.50");
        var gasDetail = service.editDetail(projectId,savedGas.getId()).contextWrite(auth()).block(WAIT);
        assertEquals("GAS",gasDetail.getBillingMethod());
        assertEquals(gas.getFormulaExpression(),gasDetail.getFormulaExpression());
        assertTrue(gasDetail.getVariablesSnapshot().stream().anyMatch(v -> v.variableCode().equals("GAS_USAGE") && v.scopeType().equals("SYSTEM")));
        StepVerifier.create(variables.create(projectId,new VariableInput("GAS_USAGE","伪造用气量",null,null,true,null)).contextWrite(auth()))
                .expectErrorMatches(failure -> TaxItemPersistenceTest.status(failure,400)).verify(WAIT);
    }

    @Test
    void existingProjectUsageIdentitySurvivesNewSystemRegistration() {
        var legacy = new FormulaVariableEntity();
        legacy.setId(UUID.randomUUID().toString());
        legacy.setProjectId(projectId);
        legacy.setVariableCode("WATER_USAGE");
        legacy.setVariableName("原用水量");
        legacy.setNameKey("原用水量");
        legacy.setEnabled(true);
        legacy.setSort(10);
        initialize(legacy);
        variableRows.insert(legacy).block(WAIT);

        var matches = variables.list(projectId).contextWrite(auth()).collectList().block(WAIT)
                .stream().filter(row -> row.variableCode().equals("WATER_USAGE")).toList();
        assertEquals(1, matches.size());
        assertEquals(legacy.getId(), matches.get(0).id());
        assertEquals("PROJECT", matches.get(0).scopeType());
        var updated = variables.update(projectId, legacy.getId(),
                new VariableInput("WATER_USAGE", "原用水量", "更新说明", 10, true, 0L))
                .contextWrite(auth()).block(WAIT);
        assertEquals(legacy.getId(), updated.id());
        assertEquals(1L, updated.version());
    }

    @Test
    void concurrentUniquenessAndCasAreEnforcedByActualPersistence() {
        var first = input("S1", "标准");
        var duplicate = input("s1", "标准");
        var results =
                Flux.merge(
                                service.create(projectId, first).materialize(),
                                service.create(projectId, duplicate).materialize())
                        .contextWrite(auth())
                        .collectList()
                        .block(WAIT);
        assertEquals(1, results.stream().filter(Signal::isOnNext).count());
        assertEquals(
                1,
                results.stream()
                        .filter(signal -> TaxItemPersistenceTest.status(signal.getThrowable(), 409))
                        .count());
        var saved = results.stream().filter(Signal::isOnNext).findFirst().orElseThrow().get();
        conflict(service.create(projectId, input("S2", saved.getStandardName())), 409);
        first.setVersion(0L);
        duplicate.setVersion(0L);
        first.setStandardName("更新甲");
        duplicate.setStandardName("更新乙");
        results =
                Flux.merge(
                                service.update(projectId, saved.getId(), first).materialize(),
                                service.update(projectId, saved.getId(), duplicate).materialize())
                        .contextWrite(auth())
                        .collectList()
                        .block(WAIT);
        assertEquals(1, results.stream().filter(Signal::isOnNext).count());
        assertEquals(
                1,
                results.stream()
                        .filter(signal -> TaxItemPersistenceTest.status(signal.getThrowable(), 409))
                        .count());
        assertEquals(1, standardRows.findById(saved.getId()).block(WAIT).getVersion());
        conflict(service.delete(projectId, saved.getId(), 0L), 409);
        var current = service.detail(projectId, saved.getId()).contextWrite(auth()).block(WAIT);
        service.delete(projectId, saved.getId(), 1L).contextWrite(auth()).block(WAIT);
        var recreated =
                service.create(projectId, input(current.getStandardCode(), "重新建档"))
                        .contextWrite(auth())
                        .block(WAIT);
        assertNotEquals(current.getStandardCode(), recreated.getStandardCode());
        assertTrue(standardRows.findById(saved.getId()).block(WAIT).getDeleted());
    }

    @Test
    void concurrentCreationGeneratesIndependentCodesAndEditingWithoutCodePreservesIdentity() {
        var inputs = List.of(input("USER-CODE", "自动编码甲"), input("USER-CODE", "自动编码乙"));
        var rows =
                Flux.fromIterable(inputs)
                        .flatMap(input -> service.create(projectId, input))
                        .contextWrite(auth())
                        .collectList()
                        .block(WAIT);
        assertEquals(2, rows.size());
        assertEquals(2, rows.stream().map(StandardView::getStandardCode).distinct().count());
        for (var row : rows) {
            assertTrue(row.getStandardCode().matches("BZ[A-F0-9]{16}"));
            assertEquals(
                    row.getStandardCode().toLowerCase(Locale.ROOT),
                    standardRows.findById(row.getId()).block(WAIT).getCodeKey());
        }
        var row = rows.get(0);
        // 老数据的人工编码同样保留，普通编辑不能重新生成或清空。
        standardRows
                .createUpdate()
                .set("standardCode", "OLD-001")
                .set("codeKey", "old-001")
                .where("id", row.getId())
                .execute()
                .block(WAIT);
        var edit = input(null, row.getStandardName());
        edit.setVersion(row.getVersion());
        var saved = service.update(projectId, row.getId(), edit).contextWrite(auth()).block(WAIT);
        assertEquals("OLD-001", saved.getStandardCode());
        assertEquals("old-001", standardRows.findById(row.getId()).block(WAIT).getCodeKey());
    }

    @Test
    void projectIsolationIssuedSubjectTaxAndDateFilteringCannotBeBypassedWithOrTerms() {
        var input = input("S1", "日期边界");
        input.setExecuteDate("2026-01-01");
        input.setCancelDate("2026-12-31");
        var saved = service.create(projectId, input).contextWrite(auth()).block(WAIT);
        var query = new QueryParamEntity();
        query.or("projectId", "eq", projectId);
        assertEquals(
                0,
                service.query("other", query, null, null, null, null)
                        .contextWrite(auth())
                        .block(WAIT)
                        .getTotal());
        conflict(service.detail("other", saved.getId()), 404);
        conflict(service.create("forbidden", input), 403);
        conflict(service.create("other", input), 409);
        for (var pair :
                Map.of(
                                "2025-12-31",
                                "NOT_STARTED",
                                "2026-01-01",
                                "EFFECTIVE",
                                "2026-12-31",
                                "EFFECTIVE",
                                "2027-01-01",
                                "EXPIRED")
                        .entrySet()) {
            var page =
                    service.query(
                                    projectId,
                                    new QueryParamEntity(),
                                    categoryId,
                                    subjectId,
                                    pair.getValue(),
                                    LocalDate.parse(pair.getKey()))
                            .contextWrite(auth())
                            .block(WAIT);
            assertEquals(1, page.getTotal(), pair.toString());
            assertEquals(pair.getValue(), page.getData().get(0).getEffectiveStatus());
        }
        var combined = new QueryParamEntity();
        combined.toQuery().nest().and("effectiveStatus", "eq", "EXPIRED")
                .or("standardName", "eq", saved.getStandardName()).end();
        assertEquals(1, service.query(projectId, combined, categoryId, subjectId, null,
                        LocalDate.of(2026, 6, 1)).contextWrite(auth()).block(WAIT).getTotal());
        var outOfRange = new QueryParamEntity();
        outOfRange.and("effectiveStatus", "eq", "EXPIRED");
        assertEquals(0, service.query(projectId, outOfRange, categoryId, subjectId, null,
                        LocalDate.of(2026, 6, 1)).contextWrite(auth()).block(WAIT).getTotal());
        subjects.createUpdate().set("enabled", false).where("id", subjectId).execute().block(WAIT);
        conflict(service.create(projectId, input("S2", "无效科目")), 409);
        StepVerifier.create(service.detail(projectId, saved.getId()))
                .expectError(
                        org.hswebframework.web.authorization.exception.UnAuthorizedException.class)
                .verify(WAIT);
    }

    @Test
    void disablingInvoiceDoesNotPreventPricingAndReissueKeepsTheChoice() {
        var row = issued.createQuery().where("projectId", projectId).and("subjectId", subjectId).fetchOne().block(WAIT);
        var refs = List.of(new SubjectService.VersionedId(row.getId(), row.getVersion()));
        conflict(projectSubjects.configure(projectId, new ProjectSubjectService.TaxBinding(refs, true, companyId, null)), 400);
        projectSubjects.configure(projectId, new ProjectSubjectService.TaxBinding(refs, false, null, null))
                .contextWrite(auth()).block(WAIT);
        projectSubjects.issue(new ProjectSubjectService.IssueInput(List.of(new ProjectSubjectService.Assignment(projectId, subjectId, categoryId))))
                .contextWrite(auth()).block(WAIT);
        var after = issued.findById(row.getId()).block(WAIT);
        assertEquals(false, after.getInvoiceEnabled());
        org.junit.jupiter.api.Assertions.assertNull(after.getTaxItemId());
        var saved = service.create(projectId, input("NO-TAX", "不开票标准")).contextWrite(auth()).block(WAIT);
        org.junit.jupiter.api.Assertions.assertNull(standardRows.findById(saved.getId()).block(WAIT).getTaxSnapshotJson());
        conflict(projectSubjects.configure(projectId, new ProjectSubjectService.TaxBinding(refs, true, companyId, taxId)), 409);
    }

    @Test
    void actualReferencesGuardTaxCompanyUnbindAndIssuedSubjectDeletion() {
        var saved = service.create(projectId, input("S1", "引用标准")).contextWrite(auth()).block(WAIT);
        conflict(taxes.state("project-a", taxId, 0L, false), 409);
        conflict(taxes.delete("project-a", taxId, 0L), 409);
        var relation =
                issued.createQuery()
                        .where("projectId", projectId)
                        .and("subjectId", subjectId)
                        .fetchOne()
                        .block(WAIT);
        conflict(projectSubjects.delete(projectId, relation.getId(), relation.getVersion()), 409);
        var other =
                companies
                        .create(
                                InvoiceCompanyPersistenceTest.input(
                                        "T" + UUID.randomUUID().toString().replace("-", "")))
                        .contextWrite(auth())
                        .block(WAIT)
                        .company();
        var second =
                projectCompanies
                        .bind(projectId, other.getId())
                        .contextWrite(auth())
                        .block(WAIT)
                        .relation();
        conflict(projectSubjects.configure(projectId, new ProjectSubjectService.TaxBinding(
                List.of(new SubjectService.VersionedId(relation.getId(), relation.getVersion())),
                true, other.getId(), taxId)), 409);
        projectCompanies.setDefault(projectId, second.getId(), 0).contextWrite(auth()).block(WAIT);
        var companyLink =
                companyLinks
                        .createQuery()
                        .where("projectId", projectId)
                        .and("companyId", companyId)
                        .fetchOne()
                        .block(WAIT);
        conflict(
                projectCompanies.unbind(projectId, companyLink.getId(), companyLink.getVersion()),
                409);
        // 隔离其它主档引用，证明标准引用本身保护公司，失败不会回写删除标志。
        companyLinks
                .createUpdate()
                .set("deleted", true)
                .setNull("defaultKey")
                .where("companyId", companyId)
                .execute()
                .block(WAIT);
        taxRows.createUpdate().set("deleted", true).where("id", taxId).execute().block(WAIT);
        conflict(companies.delete(companyId, 0), 409);
        service.delete(projectId, saved.getId(), 0L).contextWrite(auth()).block(WAIT);
        assertTrue(standardRows.findById(saved.getId()).block(WAIT).getDeleted());
        conflict(service.create(projectId, input("S1", "编码保留")), 403);
    }

    @Test
    void fullOptionsAndTaxPickerHaveRealTotalsAndExportPreservesDecimalText() throws Exception {
        var saved = service.create(projectId, input("S1", "导出")).contextWrite(auth()).block(WAIT);
        var rows = new ArrayList<SubjectEntity>();
        var relations = new ArrayList<ProjectSubjectEntity>();
        var taxOptions = new ArrayList<TaxItemEntity>();
        var subjectTemplate = subjects.findById(subjectId).block(WAIT);
        var taxTemplate = taxRows.findById(taxId).block(WAIT);
        for (int i = 0; i < 205; i++) {
            var subject = new SubjectEntity();
            org.springframework.beans.BeanUtils.copyProperties(subjectTemplate, subject);
            subject.setId(UUID.randomUUID().toString());
            subject.setName("科目" + i);
            subject.setCode("KM" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
            subject.setNameKey(subject.getId());
            rows.add(subject);
            var relation = new ProjectSubjectEntity();
            relation.setId(UUID.randomUUID().toString());
            relation.setProjectId(projectId);
            relation.setSubjectId(subject.getId());
            initialize(relation);
            relations.add(relation);
            var tax = new TaxItemEntity();
            org.springframework.beans.BeanUtils.copyProperties(taxTemplate, tax);
            tax.setId(UUID.randomUUID().toString());
            tax.setMatchKey(tax.getId());
            tax.setGoodsName(String.format("选项%03d", i));
            tax.setEnabled(i != 204);
            taxOptions.add(tax);
        }
        subjects.insertBatch(Flux.just(rows)).block(WAIT);
        issued.insertBatch(Flux.just(relations)).block(WAIT);
        taxRows.insertBatch(Flux.just(taxOptions)).block(WAIT);
        var options = service.options(projectId).contextWrite(auth()).block(WAIT);
        assertEquals(206, ((List<?>) options.get("subjects")).size());
        var definitions = (List<VariableDefinition>) options.get("variables");
        assertEquals(VariableDefinition.SYSTEM.stream().map(VariableDefinition::variableCode).toList(),
                definitions.stream().map(VariableDefinition::variableCode).toList());
        assertTrue(definitions.stream().anyMatch(row -> row.variableCode().equals("WATER_USAGE")));
        assertTrue(definitions.stream().anyMatch(row -> row.variableCode().equals("ELECTRICITY_USAGE")));
        var query = new QueryParamEntity();
        query.setPageSize(1);
        var firstPage = service.taxOptions(projectId, query).contextWrite(auth()).block(WAIT);
        assertEquals(205, firstPage.getTotal());
        assertEquals(1, firstPage.getData().size());
        query.setPageIndex(1);
        var nextPage = service.taxOptions(projectId, query).contextWrite(auth()).block(WAIT);
        assertEquals(205, nextPage.getTotal());
        assertNotEquals(firstPage.getData().get(0).getId(), nextPage.getData().get(0).getId());
        var bytes =
                service.export(projectId, query, categoryId, null, null, null)
                        .contextWrite(auth())
                        .block(WAIT);
        try (var workbook =
                org.apache.poi.ss.usermodel.WorkbookFactory.create(
                        new java.io.ByteArrayInputStream(bytes))) {
            assertEquals(
                    saved.getStandardCode(),
                    workbook.getSheetAt(0).getRow(1).getCell(0).getStringCellValue());
            assertEquals("面积", workbook.getSheetAt(0).getRow(1).getCell(3).getStringCellValue());
            assertEquals("分", workbook.getSheetAt(0).getRow(1).getCell(6).getStringCellValue());
            assertEquals("按月", workbook.getSheetAt(0).getRow(1).getCell(8).getStringCellValue());
            assertEquals("否", workbook.getSheetAt(0).getRow(1).getCell(13).getStringCellValue());
            assertEquals(
                    saved.getPrice().toPlainString(),
                    workbook.getSheetAt(0).getRow(1).getCell(5).getStringCellValue());
        }
    }

    @Test
    void variableDefinitionsProtectSystemNamesProjectBoundaryAndRealReferences() {
        conflict(
                variables.create(
                        projectId,
                        new VariableInput("STANDARD_PRICE", "伪造单价", null, null, true, null)),
                400);
        conflict(
                variables.create(
                        projectId,
                        new VariableInput("OTHER_PRICE", "收费标准_单价", null, null, true, null)),
                400);
        var input = new VariableInput("FACTOR", "项目系数", null, 10, true, null);
        var signals =
                Flux.merge(
                                variables.create(projectId, input).materialize(),
                                variables.create(projectId, input).materialize())
                        .contextWrite(auth())
                        .collectList()
                        .block(WAIT);
        assertEquals(1, signals.stream().filter(Signal::isOnNext).count());
        assertEquals(
                1,
                signals.stream()
                        .filter(s -> TaxItemPersistenceTest.status(s.getThrowable(), 409))
                        .count());
        var variable = signals.stream().filter(Signal::isOnNext).findFirst().orElseThrow().get();
        conflict(
                variables.update(
                        "other",
                        variable.id(),
                        new VariableInput("FACTOR", "新系数", null, 10, true, 0L)),
                404);
        var rule = input("CUSTOM", "变量引用");
        rule.setFormulaExpression("${STANDARD_PRICE}*${FACTOR}");
        rule.setFormulaDisplay("[费用_金额]=[收费标准_单价]*[项目系数]");
        var saved = service.create(projectId, rule).contextWrite(auth()).block(WAIT);
        conflict(variables.delete(projectId, variable.id(), 0L), 409);
        variables
                .update(
                        projectId,
                        variable.id(),
                        new VariableInput("NEW_FACTOR", "新系数", null, 10, true, 0L))
                .contextWrite(auth())
                .block(WAIT);
        var historical = service.detail(projectId, saved.getId()).contextWrite(auth()).block(WAIT);
        var historicalVariable =
                historical.getVariablesSnapshot().stream()
                        .filter(v -> v.id().equals(variable.id()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("FACTOR", historicalVariable.variableCode());
        assertEquals("项目系数", historicalVariable.variableName());
        rule.setVersion(0L);
        conflict(service.update(projectId, saved.getId(), rule), 400);
        rule.setFormulaExpression("${STANDARD_PRICE}*${NEW_FACTOR}");
        rule.setFormulaDisplay("[费用_金额]=[收费标准_单价]*[新系数]");
        var changed =
                service.update(projectId, saved.getId(), rule).contextWrite(auth()).block(WAIT);
        assertEquals(1L, changed.getFormulaVersion());
        assertEquals(
                "NEW_FACTOR",
                changed.getVariablesSnapshot().stream()
                        .filter(v -> v.id().equals(variable.id()))
                        .findFirst()
                        .orElseThrow()
                        .variableCode());
        assertEquals("FACTOR", historicalVariable.variableCode());
        conflict(variables.delete(projectId, variable.id(), 1L), 409);
        service.delete(projectId, saved.getId(), 1L).contextWrite(auth()).block(WAIT);
        variables.delete(projectId, variable.id(), 1L).contextWrite(auth()).block(WAIT);
        assertTrue(
                variables.list(projectId).contextWrite(auth()).collectList().block(WAIT).stream()
                        .noneMatch(v -> v.id().equals(variable.id())));
    }

    @Test
    void concurrentTaxDisableAndStandardSaveNeverLeaveAnActiveInvalidReference() {
        var results =
                Flux.merge(
                                service.create(projectId, input("RACE", "并发保护"))
                                        .materialize()
                                        .map(signal -> signal),
                                taxes.state("project-a", taxId, 0L, false)
                                        .materialize()
                                        .map(signal -> signal))
                        .contextWrite(auth())
                        .collectList()
                        .block(WAIT);
        assertEquals(1, results.stream().filter(Signal::isOnNext).count());
        assertEquals(
                1,
                results.stream()
                        .filter(s -> TaxItemPersistenceTest.status(s.getThrowable(), 409))
                        .count());
        int count =
                standardRows
                        .createQuery()
                        .where("projectId", projectId)
                        .and("deleted", false)
                        .count()
                        .block(WAIT);
        assertTrue(count == 0 || taxRows.findById(taxId).block(WAIT).getEnabled());
    }

    @Test
    void httpContractReturnsDecimalStringRejectsMissingVersionAndDoesNotExposeStoredJson() {
        var client =
                WebTestClient.bindToController(new StandardController(service, variables))
                        .controllerAdvice(new TaxItemPersistenceTest.HttpErrors())
                        .webFilter((exchange, chain) -> chain.filter(exchange).contextWrite(auth()))
                        .build();
        var input = input(null, "HTTP标准");
        input.setPrice("999999999999999999.99");
        var saved =
                client.post()
                        .uri(base())
                        .bodyValue(input)
                        .exchange()
                        .expectStatus()
                        .isOk()
                        .expectBody()
                        .jsonPath("$.price")
                        .isEqualTo("999999999999999999.99")
                        .jsonPath("$.variablesSnapshot[0].variableCode")
                        .isEqualTo("STANDARD_PRICE")
                        .jsonPath("$.variablesSnapshotJson")
                        .doesNotExist()
                        .returnResult();
        String id =
                com.alibaba
                        .fastjson
                        .JSON
                        .parseObject(
                                new String(
                                        saved.getResponseBody(),
                                        java.nio.charset.StandardCharsets.UTF_8))
                        .getString("id");
        client.put()
                .uri(base() + "/" + id)
                .bodyValue(input)
                .exchange()
                .expectStatus()
                .isEqualTo(409);
        var originalCode =
                service.detail(projectId, id).contextWrite(auth()).block(WAIT).getStandardCode();
        assertTrue(originalCode.matches("BZ[A-F0-9]{16}"));
        input.setVersion(0L);
        input.setStandardCode("FORGED-CODE");
        client.put()
                .uri(base() + "/" + id)
                .bodyValue(input)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.standardCode")
                .isEqualTo(originalCode);
        assertEquals(
                originalCode.toLowerCase(Locale.ROOT),
                standardRows.findById(id).block(WAIT).getCodeKey());
        client.delete().uri(base() + "/" + id).exchange().expectStatus().isBadRequest();
        client.post()
                .uri(base() + "/formula/_validate")
                .bodyValue(
                        new StandardController.FormulaInput(
                                "${STANDARD_PRICE}*2", "[费用_金额]=[收费标准_单价]*3"))
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    StandardInput input(String code, String name) {
        var input = new StandardInput();
        input.setStandardCode(code);
        input.setStandardName(name);
        input.setSubjectId(subjectId);
        input.setBillingMethod("AREA");
        input.setFormulaExpression("${STANDARD_PRICE}*${BILLING_AREA}*${PERIOD_MONTHS}");
        input.setFormulaDisplay("[费用_金额]=[收费标准_单价]*[计费面积]*[起止时间（月）]");
        input.setPrice("1.23");
        input.setChargeRoundType(2);
        input.setMantissa(0);
        input.setSettlementMethod("MONTHLY");
        input.setIsDelay(0);
        return input;
    }

    String base() {
        return "/property/finance/projects/" + projectId + "/standards";
    }

    static void initialize(FinanceEntity entity) {
        org.jetlinks.pro.property.finance.payment.FinanceDocumentNumbers.assign(entity);
        entity.setDeleted(false);
        entity.setVersion(0L);
        entity.setCreateTime(System.currentTimeMillis());
    }

    static void conflict(Mono<?> action, int status) {
        StepVerifier.create(action.contextWrite(auth()))
                .expectErrorMatches(failure -> TaxItemPersistenceTest.status(failure, status))
                .verify(WAIT);
    }

    @SpringBootConfiguration
    @EnableTransactionManagement(proxyTargetClass = true)
    @EnableEasyormRepository("org.jetlinks.pro.property.finance.entity")
    @Import({
        InvoiceCompanyService.class,
        ProjectCompanyService.class,
        TaxItemService.class,
        SubjectService.class,
        SubjectCategoryService.class,
        ArrearsService.class,
        SubjectDictionaryService.class,
        ProjectSubjectService.class,
        FormulaVariableService.class,
        StandardService.class,
        ProjectFeeInitializer.class,
        CollectionStandardSource.class,
        FinancialPeriodGate.class,
        FinancialPeriodTestSupport.class,
        ChargeFormulaParser.class
    })
    @ImportAutoConfiguration({
        EasyormConfiguration.class,
        R2dbcSqlExecutorConfiguration.class,
        R2dbcAutoConfiguration.class,
        R2dbcTransactionManagerAutoConfiguration.class,
        TransactionAutoConfiguration.class,
        EntityFactoryConfiguration.class
    })
    static class Config {
        @org.springframework.context.annotation.Bean
        FinanceScope scope() {
            return new TaxItemPersistenceTest.Config().scope();
        }
    }
}
