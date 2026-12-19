package org.jetlinks.pro.property.finance.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import java.util.List;
import org.jetlinks.pro.property.base.archive.PropertyParkingOption;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.assets.AssetPermission;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.parking.ParkingRules;
import org.jetlinks.pro.property.finance.parking.ParkingRules.Kind;
import org.jetlinks.pro.property.finance.service.ParkingChargeService.*;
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

@SpringBootTest(classes = ParkingChargePersistenceTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ParkingChargePersistenceTest {
    private static final java.time.Duration WAIT = HouseSettingPersistenceTest.WAIT;

    @Configuration
    @Import({HouseSettingPersistenceTest.Config.class, ParkingChargeService.class, CollectionStandardSource.class})
    static class Config {}

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        HouseSettingPersistenceTest.database(registry);
    }

    @Autowired ParkingChargeService service;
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
        when(houses.parkingOptions(fixture.project, null)).thenReturn(Mono.just(List.of(
                new PropertyParkingOption("B1", "地下车库", "项目/地下车库"))));
        when(houses.parkingOptions(fixture.project, "B1")).thenReturn(Mono.just(List.of(
                new PropertyParkingOption("B-018", "018", "项目/地下车库/018"),
                new PropertyParkingOption("B-019", "019", "项目/地下车库/019"))));
        configure(Kind.MONTHLY);
    }

    private void configure(Kind kind) {
        standards.createUpdate().where("id", fixture.standardId).set("billingMethod", "PARKING_" + kind)
                .set("price", new BigDecimal("120.00"))
                .set("formulaExpression", org.jetlinks.pro.property.finance.parking.ParkingBillingMode
                        .valueOf("PARKING_" + kind).formula().formulaExpression())
                .execute().block(WAIT);
    }

    @Test
    void createsOneReceivableAndRejectsDuplicateOccupancyAndUnsettledTermination() {
        var input = booking(Kind.MONTHLY, "渝A12345", "B-018");
        var saved = save(input);
        assertEquals(new BigDecimal("240.00"), saved.row().getAmount());
        assertEquals(saved.row().getId(), save(input).row().getId());
        assertEquals(1, bills.createQuery().where("projectId", fixture.project).count().block(WAIT));
        assertEquals("PARKING", bills.findById(saved.row().getReceivableId()).block(WAIT).getSourceType());
        var page = service.query(fixture.project, new QueryParamEntity(), false).contextWrite(tenantAccess()).block(WAIT);
        assertEquals("UNPAID", page.getData().get(0).paymentState());
        assertEquals(0, service.query(fixture.project, new QueryParamEntity(), true)
                .contextWrite(tenantAccess()).block(WAIT).getTotal());
        assertThrows(RuntimeException.class, () -> save(booking(Kind.OWNED, "渝A98765", "B-018")));
        assertThrows(RuntimeException.class, () -> save(booking(Kind.OWNED, "渝A12345", "B-019")));
        var check = inspect(saved.row().getId());
        assertEquals(new BigDecimal("240.00"), check.due());
        assertThrows(RuntimeException.class, () -> change(saved, Action.TERMINATION, check, null, true));
    }

    @Test
    void bookingRequiresAnIssuedSubjectMatchingTheSelectedStandard() {
        var subject = service.subjectOptions(fixture.project).single().contextWrite(tenantAccess()).block(WAIT);
        assertEquals(fixture.subjectId, subject.id());
        var choice = service.standardOptions(fixture.project, subject.id()).single()
                .contextWrite(tenantAccess()).block(WAIT);
        assertEquals(subject.id(), choice.subjectId());
        assertEquals(fixture.standardId, choice.id());
        assertThrows(RuntimeException.class, () -> service.standardOptions(fixture.project, "foreign")
                .collectList().contextWrite(tenantAccess()).block(WAIT));
        var wrong = new BookingInput(key(), "room", "link", "13800000000", "渝A12345", "B1", "B-018",
                Kind.MONTHLY, null, null, ParkingRules.today(), 2, new BigDecimal("120.00"), "foreign", choice.id(), null, null);
        var error = assertThrows(org.hswebframework.web.exception.BusinessException.class, () -> save(wrong));
        assertEquals(409, error.getStatus());
        assertEquals(0, bills.createQuery().where("projectId", fixture.project).count().block(WAIT));
    }

    @Test
    void ownedBillsChargeOnceAndReserveIndefinitely() {
        assertThrows(RuntimeException.class, () -> save(booking(Kind.OWNED, "渝A12345", "B-018")));
        configure(Kind.OWNED);
        assertEquals("PARKING_OWNED", service.standardOptions(fixture.project, fixture.subjectId).single()
                .contextWrite(tenantAccess()).block(WAIT).billingMethod());
        assertThrows(RuntimeException.class, () -> save(booking(Kind.OWNED, "渝A12345", "foreign")));
        var owned = save(booking(Kind.OWNED, "渝A12345", "B-018")).row();
        assertEquals("地下车库", owned.getGarage());
        assertNull(owned.getEndsOn());
        assertNull(owned.getMonths());
        var open = service.availableSlots(fixture.project, "B1", ParkingRules.today().plusYears(10), null)
                .contextWrite(tenantAccess()).block(WAIT);
        assertEquals(List.of("B-019"), open.stream().map(PropertyParkingOption::id).toList());
        var bill = bills.findById(owned.getReceivableId()).block(WAIT);
        assertEquals(new BigDecimal("120.00"), bill.getActualReceivableAmount());
        assertEquals(owned.getStartsOn(), bill.getPeriodEnd());
        var values = com.alibaba.fastjson.JSON.parseObject(bill.getSnapshotJson()).getJSONObject("values");
        assertFalse(values.containsKey("PARKING_MONTHS"));
        assertEquals(120, values.getIntValue("STANDARD_PRICE"));
    }

    @Test
    void temporaryBillsUseTheWholeStayAcrossMidnight() {
        configure(Kind.TEMPORARY);
        var temp = save(booking(Kind.TEMPORARY, "渝A12346", null)).row();
        assertNull(temp.getMonths());
        assertNull(temp.getSlotId());
        assertEquals(90L, temp.getParkingMinutes());
        assertEquals(new BigDecimal("180.00"), temp.getAmount());
        var bill = bills.findById(temp.getReceivableId()).block(WAIT);
        assertEquals(temp.getAmount(), bill.getActualReceivableAmount());
        assertEquals(ParkingRules.today().minusDays(1).toString(), bill.getPeriodStart());
        assertEquals(ParkingRules.today().toString(), bill.getPeriodEnd());
        var snapshot = com.alibaba.fastjson.JSON.parseObject(bill.getSnapshotJson());
        assertEquals(90, snapshot.getJSONObject("values").getIntValue("PARKING_MINUTES"));
        assertEquals(temp.getEnteredAt(), snapshot.getJSONObject("parkingInterval").getString("enteredAt"));
        assertEquals(temp.getExitedAt(), snapshot.getJSONObject("parkingInterval").getString("exitedAt"));
        assertEquals(90L, service.detail(fixture.project, temp.getId()).contextWrite(tenantAccess())
                .block(WAIT).row().getParkingMinutes());
        standards.createUpdate().where("id", fixture.standardId).set("price", BigDecimal.TEN).execute().block(WAIT);
        assertThrows(RuntimeException.class, () -> save(booking(Kind.TEMPORARY, "渝A12347", null)));
    }

    @Test
    void transfersThenTerminatesAndMakesBothSpacesReusable() {
        var saved = save(booking(Kind.WHITELIST, "渝A12345", "B-018"));
        var id = saved.row().getId();
        assertNull(saved.row().getReceivableId());
        assertEquals(1, service.query(fixture.project, new QueryParamEntity(), true)
                .contextWrite(tenantAccess()).block(WAIT).getTotal());
        var check = inspect(id);
        change(saved, Action.TRANSFER, check, "B-019", true);
        var moved = service.detail(fixture.project, id).contextWrite(tenantAccess()).block(WAIT);
        assertEquals("B-019", moved.row().getSlotId());
        assertEquals("019", moved.row().getSlot());
        assertThrows(RuntimeException.class, () -> change(moved, Action.TERMINATION, check, null, true));
        save(booking(Kind.WHITELIST, "渝A98765", "B-018"));
        change(moved, Action.TERMINATION, inspect(id), null, true);
        var closed = service.detail(fixture.project, id).contextWrite(tenantAccess()).block(WAIT);
        assertEquals("TERMINATED", closed.vehicleState());
        save(booking(Kind.WHITELIST, "渝A12345", "B-019"));
        for (var action : Action.values()) {
            var history = service.history(fixture.project, action, new QueryParamEntity())
                    .contextWrite(tenantAccess()).block(WAIT);
            assertEquals(1, history.getTotal());
        }
    }

    @Test
    void monthEndAndFreeVehiclesUsePrototypeRules() {
        assertEquals(LocalDate.of(2026, 2, 27), ParkingRules.monthlyEnd(LocalDate.of(2026, 1, 31), 1));
        assertEquals(new BigDecimal("0.00"), ParkingRules.amount(Kind.WHITELIST, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> ParkingRules.amount(Kind.TEMPORARY, new BigDecimal("1.001"), null, 60L));
        assertEquals(new BigDecimal("0.17"), ParkingRules.amount(Kind.TEMPORARY, BigDecimal.TEN, null, 1L));
        assertEquals(new BigDecimal("0.01"), ParkingRules.amount(Kind.TEMPORARY, new BigDecimal("0.30"), null, 1L));
    }

    @Test
    void rejectsInvalidIntervalsAndOutOfPeriodParking() {
        configure(Kind.TEMPORARY);
        var start = ParkingRules.today().minusDays(1) + " 23:00";
        for (String end : new String[] {null, start, "2025-02-29 12:00", ParkingRules.today().minusDays(1) + " 22:59"}) {
            var invalid = new BookingInput(key(), "room", "link", "13800000000", "渝A12345", "B1", null,
                    Kind.TEMPORARY, null, null, null, null, new BigDecimal("120.00"), fixture.subjectId,
                    fixture.standardId, start, end);
            var error = assertThrows(org.hswebframework.web.exception.BusinessException.class, () -> save(invalid));
            assertEquals(400, error.getStatus());
        }
        standards.createUpdate().where("id", fixture.standardId).set("executeDate", ParkingRules.today().toString())
                .execute().block(WAIT);
        assertThrows(RuntimeException.class, () -> save(booking(Kind.TEMPORARY, "渝A12345", null)));
        assertEquals(0, bills.createQuery().where("projectId", fixture.project).count().block(WAIT));
    }

    @Test
    void originalSpaceCanBeRetainedUntilTheVehicleTerminates() {
        var saved = save(booking(Kind.WHITELIST, "渝A12345", "B-018"));
        var id = saved.row().getId();
        change(saved, Action.TRANSFER, inspect(id), "B-019", false);
        assertTrue(service.availableSlots(fixture.project, "B1", ParkingRules.today(), null)
                .contextWrite(tenantAccess()).block(WAIT).isEmpty());
        assertThrows(RuntimeException.class, () -> save(booking(Kind.WHITELIST, "渝A98765", "B-018")));
        var moved = service.detail(fixture.project, id).contextWrite(tenantAccess()).block(WAIT);
        change(moved, Action.TERMINATION, inspect(id), null, true);
        save(booking(Kind.WHITELIST, "渝A98765", "B-018"));
    }

    @Test
    void scopeDeniesListCountAndDetailForUnapprovedSpaces() {
        var saved = save(booking(Kind.WHITELIST, "渝A12345", "B-018"));
        var holder = mock(AssetsHolder.class);
        when(holder.isScopeIgnored(any(AssetType.class))).thenReturn(Mono.just(false));
        when(holder.filter(any(Flux.class), any(AssetType.class), any(java.util.function.Function.class),
                any(AssetPermission[].class))).thenReturn(Flux.empty());
        when(holder.assertPermission(anyString(), anyCollection(), any())).thenAnswer(call ->
                call.<java.util.Collection<String>>getArgument(1).contains("room")
                        ? Mono.error(FinanceScope.error("permission_denied", 403)) : Mono.empty());
        var restricted = tenantAccess().put(AssetsHolder.class, holder);
        for (boolean activeOnly : new boolean[] {false, true}) {
            assertEquals(0, service.query(fixture.project, new QueryParamEntity(), activeOnly)
                    .contextWrite(restricted).block(WAIT).getTotal());
        }
        assertThrows(RuntimeException.class, () -> service.detail(fixture.project, saved.row().getId())
                .contextWrite(restricted).block(WAIT));
    }

    private BookingInput booking(Kind kind, String plate, String slot) {
        return new BookingInput(key(), "room", "link", "13800000000", plate, "B1", slot,
                kind, null, null, ParkingRules.today(), 2, new BigDecimal("120.00"), fixture.subjectId, fixture.standardId,
                kind == Kind.TEMPORARY ? ParkingRules.today().minusDays(1) + " 23:00" : null,
                kind == Kind.TEMPORARY ? ParkingRules.today() + " 00:30" : null);
    }

    private Booking save(BookingInput input) {
        return service.create(fixture.project, input).contextWrite(tenantAccess()).block(WAIT);
    }

    private Inspection inspect(String id) {
        return service.inspect(fixture.project, id).contextWrite(tenantAccess()).block(WAIT);
    }

    private void change(Booking booking, Action action, Inspection check, String slot, boolean release) {
        service.change(fixture.project, booking.row().getId(), action,
                new ChangeInput(key(), booking.row().getVersion(), check.fingerprint(), "B1", slot, release, "测试"))
                .contextWrite(tenantAccess()).block(WAIT);
    }

    private static String key() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
