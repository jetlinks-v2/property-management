package org.jetlinks.pro.property.finance.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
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

    @BeforeEach
    void prepare() {
        fixture = new HouseSettingPersistenceTest();
        fixture.archive = houses;
        fixture.subjectRows = subjects;
        fixture.subjects = issued;
        fixture.standards = standards;
        fixture.setup();
        when(companies.company("company", true)).thenReturn(Mono.just(new FinanceCompanyEntity()));
        standards.createUpdate().where("id", fixture.standardId).set("billingMethod", "CUSTOM")
                .set("formulaExpression", "${STANDARD_PRICE}").execute().block(WAIT);
    }

    @Test
    void createsOneReceivableAndRejectsDuplicateOccupancyAndUnsettledTermination() {
        var input = booking(Kind.MONTHLY, "渝A12345", "B-018");
        var saved = save(input);
        assertEquals(new BigDecimal("240.00"), saved.row().getAmount());
        assertEquals(saved.row().getId(), save(input).row().getId());
        assertEquals(1, bills.createQuery().where("projectId", fixture.project).count().block(WAIT));
        assertEquals("PARKING", bills.findById(saved.row().getReceivableId()).block(WAIT).getSourceType());
        var page = service.query(fixture.project, new QueryParamEntity(), false).contextWrite(fixture.allowed()).block(WAIT);
        assertEquals("UNPAID", page.getData().get(0).paymentState());
        assertEquals(0, service.query(fixture.project, new QueryParamEntity(), true)
                .contextWrite(fixture.allowed()).block(WAIT).getTotal());
        assertThrows(RuntimeException.class, () -> save(booking(Kind.OWNED, "渝A98765", "B-018")));
        assertThrows(RuntimeException.class, () -> save(booking(Kind.OWNED, "渝A12345", "B-019")));
        var check = inspect(saved.row().getId());
        assertEquals(new BigDecimal("240.00"), check.due());
        assertThrows(RuntimeException.class, () -> change(saved, Action.TERMINATION, check, null, true));
    }

    @Test
    void transfersThenTerminatesAndMakesBothSpacesReusable() {
        var saved = save(booking(Kind.WHITELIST, "渝A12345", "B-018"));
        var id = saved.row().getId();
        assertNull(saved.row().getReceivableId());
        assertEquals(1, service.query(fixture.project, new QueryParamEntity(), true)
                .contextWrite(fixture.allowed()).block(WAIT).getTotal());
        var check = inspect(id);
        change(saved, Action.TRANSFER, check, "B-019", true);
        var moved = service.detail(fixture.project, id).contextWrite(fixture.allowed()).block(WAIT);
        assertEquals("B-019", moved.row().getSlot());
        assertThrows(RuntimeException.class, () -> change(moved, Action.TERMINATION, check, null, true));
        save(booking(Kind.WHITELIST, "渝A98765", "B-018"));
        change(moved, Action.TERMINATION, inspect(id), null, true);
        var closed = service.detail(fixture.project, id).contextWrite(fixture.allowed()).block(WAIT);
        assertEquals("TERMINATED", closed.vehicleState());
        save(booking(Kind.WHITELIST, "渝A12345", "B-019"));
        for (var action : Action.values()) {
            var history = service.history(fixture.project, action, new QueryParamEntity())
                    .contextWrite(fixture.allowed()).block(WAIT);
            assertEquals(1, history.getTotal());
        }
    }

    @Test
    void monthEndAndFreeVehiclesUsePrototypeRules() {
        assertEquals(LocalDate.of(2026, 2, 27), ParkingRules.end(Kind.MONTHLY, LocalDate.of(2026, 1, 31), 1));
        assertEquals(new BigDecimal("0.00"), ParkingRules.amount(Kind.WHITELIST, null, null));
        assertThrows(IllegalArgumentException.class, () -> ParkingRules.amount(Kind.TEMPORARY, new BigDecimal("1.001"), null));
    }

    @Test
    void originalSpaceCanBeRetainedUntilTheVehicleTerminates() {
        var saved = save(booking(Kind.WHITELIST, "渝A12345", "B-018"));
        var id = saved.row().getId();
        change(saved, Action.TRANSFER, inspect(id), "B-019", false);
        assertThrows(RuntimeException.class, () -> save(booking(Kind.WHITELIST, "渝A98765", "B-018")));
        var moved = service.detail(fixture.project, id).contextWrite(fixture.allowed()).block(WAIT);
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
        var restricted = fixture.allowed().put(AssetsHolder.class, holder);
        for (boolean activeOnly : new boolean[] {false, true}) {
            assertEquals(0, service.query(fixture.project, new QueryParamEntity(), activeOnly)
                    .contextWrite(restricted).block(WAIT).getTotal());
        }
        assertThrows(RuntimeException.class, () -> service.detail(fixture.project, saved.row().getId())
                .contextWrite(restricted).block(WAIT));
    }

    private BookingInput booking(Kind kind, String plate, String slot) {
        return new BookingInput(key(), "room", "link", "13800000000", plate, "B1", slot,
                kind, null, null, ParkingRules.today(), 2, new BigDecimal("120.00"), fixture.standardId);
    }

    private Booking save(BookingInput input) {
        return service.create(fixture.project, input).contextWrite(fixture.allowed()).block(WAIT);
    }

    private Inspection inspect(String id) {
        return service.inspect(fixture.project, id).contextWrite(fixture.allowed()).block(WAIT);
    }

    private void change(Booking booking, Action action, Inspection check, String slot, boolean release) {
        service.change(fixture.project, booking.row().getId(), action,
                new ChangeInput(key(), booking.row().getVersion(), check.fingerprint(), "B1", slot, release, "测试"))
                .contextWrite(fixture.allowed()).block(WAIT);
    }

    private static String key() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
