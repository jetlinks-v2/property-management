package org.jetlinks.pro.property.finance.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.property.base.archive.PropertyHouseContext;
import org.jetlinks.pro.property.base.archive.PropertyHouseInfo;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.sharedcharge.SharedChargeInput;
import org.jetlinks.pro.property.finance.sharedcharge.SharedChargeMath;
import org.jetlinks.pro.property.finance.sharedcharge.SharedChargeMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

@SpringBootTest(classes = SharedChargePersistenceTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class SharedChargePersistenceTest {
    private static final java.time.Duration WAIT = HouseSettingPersistenceTest.WAIT;
    private static final LocalDate START = LocalDate.of(2026, 8, 1);
    private static final LocalDate END = LocalDate.of(2026, 8, 31);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        HouseSettingPersistenceTest.database(registry);
    }

    @Configuration
    @Import({HouseSettingPersistenceTest.Config.class, SharedChargeService.class, CollectionStandardSource.class})
    static class Config {}

    @Autowired SharedChargeService service;
    @Autowired HouseArchiveSource houses;
    @Autowired ReactiveRepository<SubjectEntity, String> subjects;
    @Autowired ReactiveRepository<ProjectSubjectEntity, String> issued;
    @Autowired ReactiveRepository<StandardEntity, String> standards;
    @Autowired ReactiveRepository<ReceivableEntity, String> bills;
    @MockitoBean InvoiceCompanyService companies;
    private HouseSettingPersistenceTest fixture;

    private reactor.util.context.Context tenantAccess() {
        return fixture.allowed().delete(org.jetlinks.pro.assets.scope.AssetScopeContext.class)
                .putAll(org.jetlinks.pro.tenant.holder.TenantHolder.makeCurrent("tenant-a").readOnly());
    }

    @BeforeEach
    void prepare() {
        fixture = new HouseSettingPersistenceTest();
        fixture.archive = houses;
        fixture.subjectRows = subjects;
        fixture.subjects = issued;
        fixture.standards = standards;
        fixture.setup();
        when(companies.company("company", true)).thenReturn(Mono.just(new FinanceCompanyEntity()));
        when(houses.context(eq(fixture.project), anyString(), anyBoolean())).thenAnswer(call -> {
            String id = call.getArgument(1);
            var sample = fixture.context(id);
            return Mono.just(new PropertyHouseContext(
                    new PropertyHouseInfo(id, fixture.project, id, "园区/1栋/" + id, "room", "房间", null,
                            new BigDecimal("80"), new BigDecimal("100"), null, null, 1L), sample.customers()));
        });
    }

    @Test
    void issuedEnabledSubjectsAreVisibleBeforeSharedStandardsAreConfigured() {
        var choices = service.subjects(fixture.project).collectList().contextWrite(tenantAccess()).block(WAIT);
        assertEquals(List.of(fixture.subjectId), choices.stream().map(SubjectEntity::getId).toList());
        assertTrue(service.options(fixture.project, fixture.subjectId).collectList().contextWrite(tenantAccess()).block(WAIT).isEmpty());

        method(SharedChargeMode.SHARED_FIXED);
        assertThrows(RuntimeException.class, () -> service.options(fixture.project, "foreign")
                .collectList().contextWrite(tenantAccess()).block(WAIT));
        var available = service.options(fixture.project, fixture.subjectId).collectList().contextWrite(tenantAccess()).block(WAIT);
        assertEquals(List.of(fixture.standardId), available.stream().map(StandardEntity::getId).toList());

        subjects.createUpdate().where("id", fixture.subjectId).set("enabled", false).execute().block(WAIT);
        assertThrows(RuntimeException.class, () -> service.options(fixture.project, fixture.subjectId)
                .collectList().contextWrite(tenantAccess()).block(WAIT));
        assertTrue(service.subjects(fixture.project).collectList().contextWrite(tenantAccess()).block(WAIT).isEmpty());
    }

    @Test
    void areaAmountsPreserveEveryCentAndAreIndependentOfInputOrder() {
        var shares = SharedChargeMath.divide(new BigDecimal("280.00"), List.of(
                new SharedChargeMath.Weight("b", new BigDecimal("110")),
                new SharedChargeMath.Weight("a", new BigDecimal("110")),
                new SharedChargeMath.Weight("c", new BigDecimal("110"))));
        assertEquals(List.of(new BigDecimal("93.33"), new BigDecimal("93.34"), new BigDecimal("93.33")), shares);
    }

    @Test
    void persistsBillsAndReplaysConfirmationAndRejectsOverlappingPeriods() {
        method(SharedChargeMode.SHARED_TOTAL);
        var input = input(START, END, "280.00", null, "room", "job", "failed-job");
        var quote = service.preview(fixture.project, input).contextWrite(restricted()).block(WAIT);
        assertEquals(new BigDecimal("280.00"), quote.batch().getAmount());
        assertEquals(3, quote.batch().getReceivableCount());
        var submit = new SharedChargeInput(input.standardId(), START, END, END, END, input.totalAmount(),
                null, input.houses(), UUID.randomUUID().toString().replace("-", ""), quote.fingerprint());
        String batch = service.create(fixture.project, submit).contextWrite(tenantAccess()).block(WAIT).batch().getId();
        assertEquals(batch, service.create(fixture.project, submit).contextWrite(tenantAccess()).block(WAIT).batch().getId());
        var created = bills.createQuery().where("sharedChargeId", batch).fetch().collectList().block(WAIT);
        assertEquals(3, created.size());
        for (var bill : created) {
            var values = com.alibaba.fastjson.JSON.parseObject(bill.getSnapshotJson()).getJSONObject("values");
            assertEquals(280, values.getIntValue("SHARED_TOTAL_AMOUNT"));
            assertEquals(quote.lines().get(0).getBuildingArea().intValue(), values.getIntValue("SHARED_HOUSE_AREA"));
            assertEquals(3 * values.getIntValue("SHARED_HOUSE_AREA"), values.getIntValue("SHARED_TOTAL_AREA"));
            assertEquals(0, bill.getActualReceivableAmount().compareTo(values.getBigDecimal("SHARED_AMOUNT")));
            assertFalse(values.containsKey("SHARED_USAGE"));
        }
        assertEquals(new BigDecimal("280.00"), created.stream().map(ReceivableEntity::getActualReceivableAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        assertTrue(created.stream().allMatch(row -> "SHARED_CHARGE".equals(row.getSourceType()) && row.getBillNo() != null));
        assertEquals(1, service.query(fixture.project, new QueryParamEntity(), "园区/1栋")
                .contextWrite(tenantAccess()).block(WAIT).getTotal());
        assertEquals(0, service.query(fixture.project, new QueryParamEntity(), "园区/2栋")
                .contextWrite(tenantAccess()).block(WAIT).getTotal());
        assertEquals(0, service.query(fixture.project, new QueryParamEntity(), null)
                .contextWrite(restricted()).block(WAIT).getTotal());
        assertEquals(0, service.query(fixture.project, new QueryParamEntity(), null)
                .contextWrite(restricted("unrelated")).block(WAIT).getTotal());
        assertThrows(RuntimeException.class, () -> service.detail(fixture.project, batch)
                .contextWrite(restricted()).block(WAIT));
        var overlap = input(END, END.plusDays(10), "100.00", null, "room");
        assertThrows(RuntimeException.class, () -> service.preview(fixture.project, overlap).contextWrite(tenantAccess()).block(WAIT));
    }

    @Test
    void stalePreviewWritesNothingAndTinyAmountOnlyCreatesOneReceivable() {
        method(SharedChargeMode.SHARED_TOTAL);
        var input = input(START, END, "0.01", null, "room", "job");
        var quote = service.preview(fixture.project, input).contextWrite(tenantAccess()).block(WAIT);
        assertEquals(1, quote.batch().getReceivableCount());
        var requestId = UUID.randomUUID().toString().replace("-", "");
        var stale = new SharedChargeInput(input.standardId(), START, END, END, END, "0.02",
                null, input.houses(), requestId, quote.fingerprint());
        assertThrows(RuntimeException.class, () -> service.create(fixture.project, stale).contextWrite(tenantAccess()).block(WAIT));
        assertEquals(0, bills.createQuery().where("projectId", fixture.project).count().block(WAIT));
        var valid = new SharedChargeInput(input.standardId(), START, END, END, END, input.totalAmount(),
                null, input.houses(), requestId, quote.fingerprint());
        var saved = service.create(fixture.project, valid).contextWrite(tenantAccess()).block(WAIT);
        assertEquals(2, saved.lines().size());
        assertEquals(1, bills.createQuery().where("sharedChargeId", saved.batch().getId()).count().block(WAIT));
    }

    @Test
    void usageAndFixedAreCalculatedFromStandardPrice() {
        method(SharedChargeMode.SHARED_USAGE);
        var usage = service.preview(fixture.project, input(START, END, null, "68.4", "room", "job", "failed-job"))
                .contextWrite(tenantAccess()).block(WAIT);
        assertEquals(new BigDecimal("171.00"), usage.batch().getAmount());
        method(SharedChargeMode.SHARED_FIXED);
        var fixed = service.preview(fixture.project, input(START, END, null, null, "room", "job"))
                .contextWrite(tenantAccess()).block(WAIT);
        assertEquals(new BigDecimal("70.00"), fixed.batch().getAmount());
        assertTrue(fixed.lines().stream().allMatch(row -> row.getAmount().equals(new BigDecimal("35.00"))));
    }

    @Test
    void usageAndFixedBillSnapshotsOnlyContainTheirOwnInputsAndResult() {
        for (var mode : List.of(SharedChargeMode.SHARED_USAGE, SharedChargeMode.SHARED_FIXED)) {
            method(mode);
            var fixed = mode == SharedChargeMode.SHARED_FIXED;
            var input = input(START, END, null, fixed ? null : "68.4", fixed ? "room" : "job");
            var quote = service.preview(fixture.project, input).contextWrite(tenantAccess()).block(WAIT);
            var submit = new SharedChargeInput(input.standardId(), START, END, END, END, null, input.usage(),
                    input.houses(), UUID.randomUUID().toString().replace("-", ""), quote.fingerprint());
            var saved = service.create(fixture.project, submit).contextWrite(tenantAccess()).block(WAIT);
            var bill = bills.findById(saved.lines().get(0).getReceivableId()).block(WAIT);
            var values = com.alibaba.fastjson.JSON.parseObject(bill.getSnapshotJson()).getJSONObject("values");
            assertEquals(mode.formula().variablesSnapshot().stream().map(v -> v.variableCode())
                    .collect(java.util.stream.Collectors.toSet()), values.keySet());
            if (fixed) {
                assertEquals(35, values.getIntValue("SHARED_FIXED_PRICE"));
            } else {
                assertEquals(0, new BigDecimal("68.4").compareTo(values.getBigDecimal("SHARED_USAGE")));
                assertEquals(0, new BigDecimal("2.50").compareTo(values.getBigDecimal("STANDARD_PRICE")));
            }
            assertEquals(0, bill.getActualReceivableAmount().compareTo(values.getBigDecimal("SHARED_AMOUNT")));
        }
    }

    private void method(SharedChargeMode mode) {
        standards.createUpdate().set("billingMethod", mode.name()).set("formulaDisplay", mode.formula().formulaDisplay())
                .set("formulaExpression", mode.formula().formulaExpression())
                .set("price", new BigDecimal(mode == SharedChargeMode.SHARED_FIXED ? "35.00" : "2.50"))
                .where("id", fixture.standardId).execute().block(WAIT);
    }

    private SharedChargeInput input(LocalDate start, LocalDate end, String amount, String usage, String... spaces) {
        return new SharedChargeInput(fixture.standardId, start, end, end, end, amount, usage,
                java.util.Arrays.stream(spaces).map(space -> new SharedChargeInput.House(space, null)).toList(), null, null);
    }

    private Context restricted() {
        return restricted("room");
    }

    private Context restricted(String allowedSpace) {
        var holder = mock(AssetsHolder.class);
        when(holder.isScopeIgnored(any(AssetType.class))).thenReturn(Mono.just(false));
        when(holder.assertPermission(anyString(), anyCollection(), any())).thenAnswer(call ->
                call.<java.util.Collection<String>>getArgument(1).contains("job")
                        ? Mono.error(FinanceScope.error("permission_denied", 403)) : Mono.empty());
        when(holder.filter(any(Flux.class), any(AssetType.class), any(java.util.function.Function.class),
                any(org.jetlinks.pro.assets.AssetPermission[].class))).thenAnswer(call ->
                call.<Flux<String>>getArgument(0).filter(allowedSpace::equals));
        return tenantAccess().put(AssetsHolder.class, holder);
    }
}
