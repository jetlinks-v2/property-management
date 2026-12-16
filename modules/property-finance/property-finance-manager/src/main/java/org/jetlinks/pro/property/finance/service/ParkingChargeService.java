package org.jetlinks.pro.property.finance.service;

import org.jetlinks.pro.property.finance.parking.ParkingBillingMode;
import static org.jetlinks.pro.property.finance.parking.ParkingRules.today;
import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import com.alibaba.fastjson.JSON;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.apache.commons.codec.digest.DigestUtils;
import org.hswebframework.ezorm.core.param.SqlTerm;
import org.hswebframework.ezorm.rdb.executor.SqlRequests;
import org.hswebframework.ezorm.rdb.executor.wrapper.ResultWrappers;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.ezorm.rdb.operator.DatabaseOperator;
import org.hswebframework.ezorm.rdb.operator.dml.query.SelectColumn;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.crud.query.QueryHelper;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.archive.PropertyHouseContext;
import org.jetlinks.pro.property.base.archive.PropertyHousePage;
import org.jetlinks.pro.property.base.archive.PropertyParkingOption;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.parking.ParkingRules;
import org.jetlinks.pro.tenant.holder.TenantHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class ParkingChargeService {
    private static final AssetType SPACE = AssetType.of("space");
    private static final String UNLIMITED = "9999-12-31";
    private final FinanceScope scope;
    private final FinancialPeriodGate periods;
    private final HouseArchiveSource houses;
    private final CollectionStandardSource standardSource;
    private final InvoiceCompanyService companies;
    private final DatabaseOperator database;
    private final ReactiveRepository<ParkingBookingEntity, String> bookings;
    private final ReactiveRepository<ParkingChangeEntity, String> changes;
    private final ReactiveRepository<StandardEntity, String> standards;
    private final ReactiveRepository<ReceivableEntity, String> bills;
    private final ReactiveRepository<ReceivableLogEntity, String> logs;

    public enum Action { TRANSFER, TERMINATION }
    public record BookingInput(String requestId, String spaceId, String relationshipId, String phone, String plate,
            String garageId, String slotId, ParkingRules.Kind kind, String color, String model, LocalDate startsOn,
            Integer months, BigDecimal unitPrice, String subjectId, String standardId,
            String enteredAt, String exitedAt) {}
    public record ChangeInput(String requestId, Long version, String inspection, String targetGarageId, String targetSlotId,
            Boolean releaseOriginal, String reason) {}
    public record SubjectChoice(String id, String name) {}
    public record StandardChoice(String id, String billingMethod, String subjectId, String standardName, String price, String startsOn, String endsOn) {}
    public record Booking(@JsonUnwrapped ParkingBookingEntity row, String paymentState, String vehicleState,
            boolean collectible, boolean changeable,
            @JsonSerialize(using = ToStringSerializer.class) BigDecimal paid,
            @JsonSerialize(using = ToStringSerializer.class) BigDecimal due) {}
    public record Inspection(List<Booking> bookings,
            @JsonSerialize(using = ToStringSerializer.class) BigDecimal due,
            @JsonSerialize(using = ToStringSerializer.class) BigDecimal paid, boolean blocked, String fingerprint) {}

    public Mono<PagerResult<Booking>> query(String project, QueryParamEntity input, boolean activeOnly) {
        var query = page(project, input);
        return scope.project(project, CrudAssetPermission.read)
                .then(Mono.defer(() -> FinanceSpaceQuery.inject(query, bookings, CrudAssetPermission.read)))
                .flatMap(allowed -> activeOnly ? activeBookings(project, allowed)
                        : QueryHelper.queryPager(allowed, bookings::createQuery))
                .flatMap(result -> views(result.getData())
                        .map(rows -> PagerResult.of(result.getTotal(), rows, query)));
    }

    private Mono<PagerResult<ParkingBookingEntity>> activeBookings(String project, QueryParamEntity query) {
        var day = today().toString();
        var scopeQuery = query.clone();
        scopeQuery.setPaging(false);
        scopeQuery.setSorts(List.of());
        var base = bookings.nativeQuery().setParam(scopeQuery).select(SelectColumn.of("id", "id"),
                SelectColumn.of("slot", "slot"), SelectColumn.of("terminatedOn", "terminated"),
                SelectColumn.of("startsOn", "starts"), SelectColumn.of("endsOn", "ends"),
                SelectColumn.of("receivableId", "bill"), SelectColumn.of("createTime", "created")).getSql();
        var from = " from (" + base.getSql() + ") parking where parking.slot is not null "
                + "and parking.terminated is null and parking.starts<=? and (parking.ends is null or parking.ends>=?) "
                + "and (parking.bill is null or parking.bill in (select id from pm_fin_receivable where project_id=? "
                + "and deleted=false and arrears=0 and (split is null or split=false)))";
        var args = new ArrayList<>(Arrays.asList(base.getParameters()));
        args.addAll(List.of(day, day, project));
        var pageArgs = new ArrayList<>(args);
        pageArgs.add(query.getPageSize());
        pageArgs.add((long) query.getPageSize() * query.getPageIndex());
        return select("select count(*) as total" + from, args).single().flatMap(result ->
                select("select parking.id" + from + " order by parking.created desc, parking.id desc limit ? offset ?", pageArgs)
                        .map(item -> (String) item.get("id")).collectList()
                        .flatMap(ids -> bookings.findById(ids).collectMap(ParkingBookingEntity::getId)
                                .map(rows -> PagerResult.of(((Number) result.get("total")).intValue(),
                                        ids.stream().map(rows::get).filter(Objects::nonNull).toList(), query))));
    }

    private Flux<Map<String, Object>> select(String sql, List<Object> parameters) {
        return database.sql().reactive().select(SqlRequests.of(sql, parameters.toArray()), ResultWrappers.map());
    }


    public Mono<PagerResult<ParkingChangeEntity>> history(String project, Action action, QueryParamEntity input) {
        var query = page(project, input);
        query.toNestQuery(w -> w.and("kind", action.name()));
        return scope.project(project, CrudAssetPermission.read)
                .then(Mono.defer(() -> FinanceSpaceQuery.inject(query, changes, CrudAssetPermission.read)))
                .flatMap(allowed -> QueryHelper.queryPager(allowed, changes::createQuery));
    }

    public Mono<Booking> detail(String project, String id) {
        return authorized(project, id, CrudAssetPermission.read)
                .flatMap(row -> views(List.of(row))).map(rows -> rows.get(0));
    }

    public Mono<Inspection> inspect(String project, String id) {
        return authorized(project, id, CrudAssetPermission.read)
                .flatMap(row -> inspect(row, CrudAssetPermission.read));
    }

    public Mono<List<PropertyParkingOption>> parkingOptions(String project, String garageId) {
        return scope.project(project, CrudAssetPermission.read)
                .then(Mono.defer(() -> houses.parkingOptions(project, garageId)));
    }

    /** 仅从有权选择的车位中剔除冲突，不向办理人暴露其他车辆、业主或账务。 */
    public Mono<List<PropertyParkingOption>> availableSlots(
            String project, String garageId, LocalDate startsOn, LocalDate endsOn) {
        if (startsOn == null || endsOn != null && endsOn.isBefore(startsOn))
            return Mono.error(error("parking_input", 400));
        String from = startsOn.toString();
        String until = endsOn == null ? UNLIMITED : endsOn.toString();
        return parkingOptions(project, garageId).flatMap(options -> {
            if (options.isEmpty()) return Mono.just(List.of());
            var booked = bookings.createQuery().where("projectId", project).and("garageId", garageId)
                    .and("deleted", false).isNull("terminatedOn").and("startsOn", "lte", until)
                    .accept(SqlTerm.of("(ends_on is null or ends_on>=?)", from))
                    .fetch().mapNotNull(ParkingBookingEntity::getSlotId);
            var retained = changes.createQuery().where("projectId", project).and("garageId", garageId)
                    .and("deleted", false).and("kind", "TRANSFER").and("releaseOriginal", false)
                    .and("retainThrough", "gte", from).fetch().mapNotNull(ParkingChangeEntity::getSlotId);
            return Flux.concat(booked, retained).collect(java.util.stream.Collectors.toSet())
                    .map(taken -> options.stream().filter(option -> !taken.contains(option.id())).toList());
        });
    }

    private Mono<PropertyParkingOption> option(String project, String parentId, String id) {
        return houses.parkingOptions(project, parentId)
                .flatMapIterable(rows -> rows)
                .filter(row -> row.id().equals(id))
                .next()
                .switchIfEmpty(Mono.error(error("parking_space", 409)));
    }

    private Mono<Void> resolveSpace(ParkingBookingEntity row) {
        var project = row.getProjectId();
        return option(project, null, row.getGarageId()).flatMap(garage -> {
            row.setGarage(garage.name());
            if (row.getSlotId() == null) return Mono.empty();
            return option(project, garage.id(), row.getSlotId()).doOnNext(slot -> row.setSlot(slot.name())).then();
        });
    }

    public Flux<SubjectChoice> subjectOptions(String project) {
        return scope.project(project, CrudAssetPermission.read)
                .thenMany(standardSource.issuedSubjects(project))
                .map(subject -> new SubjectChoice(subject.getId(), subject.getName()));
    }

    public Flux<StandardChoice> standardOptions(String project, String subjectId) {
        return scope.project(project, CrudAssetPermission.read)
                .thenMany(standardSource.options(project, subjectId, ParkingBillingMode.CODES))
                .filter(ParkingChargeService::parkingStandard)
                .map(row -> new StandardChoice(row.getId(), row.getBillingMethod(), row.getSubjectId(), row.getStandardName(),
                        row.getPrice().toPlainString(), row.getExecuteDate(), row.getCancelDate()));
    }

    public Mono<PropertyHousePage> houses(String project, String keyword, int page, int size) {
        return scope.project(project, CrudAssetPermission.read).then(houses.houses(project, null, keyword, page, size));
    }

    public Mono<PropertyHouseContext> house(String project, String space) {
        return scope.project(project, CrudAssetPermission.read)
                .then(AssetsHolder.assertPermission(SPACE, space, CrudAssetPermission.read))
                .then(houses.context(project, space, false));
    }

    @Transactional
    public Mono<Booking> create(String project, BookingInput input) {
        return scope.project(project, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> {
                    var day = today();
                    var row = draft(project, input);
                    var replay = find(project, row.getId())
                            .flatMap(saved -> permit(saved, CrudAssetPermission.save))
                            .flatMap(saved -> {
                                requireMatch(saved.getFingerprint(), row.getFingerprint());
                                return views(List.of(saved)).map(rows -> rows.get(0));
                            });
                    return periods.lock(project).flatMap(control -> replay
                            .switchIfEmpty(Mono.defer(() -> periods.assertOpen(control, day)
                                    .then(Mono.defer(() -> persist(row, input, auth, control, day))))));
                });
    }

    private Mono<Booking> persist(ParkingBookingEntity row, BookingInput input, Authentication auth,
            FinancialPeriodControlEntity control, LocalDate day) {
        String project = row.getProjectId();
        return AssetsHolder.assertPermission(SPACE, row.getSpaceId(), CrudAssetPermission.save)
                .then(Mono.defer(() -> resolveSpace(row)))
                .then(checkAvailability(row, row.getGarageId(), row.getSlotId(), row.getStartsOn(), row.getEndsOn(), List.of()))
                .then(Mono.defer(() -> houses.context(project, row.getSpaceId(), true)))
                .flatMap(house -> {
                    var customer = house.customers().stream()
                            .filter(item -> "owner".equals(item.nature()) && Objects.equals(item.relationshipId(), input.relationshipId()))
                            .findFirst().orElseThrow(() -> error("parking_customer", 409));
                    InvoiceCompanyService.init(row, auth);
                    row.setCustomerId(customer.customerId());
                    row.setCustomerName(customer.name());
                    row.setFullName(house.house().fullName());
                    if (input.kind() == ParkingRules.Kind.WHITELIST) {
                        row.setAmount(BigDecimal.ZERO.setScale(2));
                        return bookings.insert(row).thenReturn(view(row, null));
                    }
                    return standards.createQuery().where("id", text(input.standardId(), 64))
                            .and("projectId", project).and("deleted", false).fetchOne()
                            .switchIfEmpty(Mono.error(error("parking_standard", 409)))
                            .flatMap(initial -> (initial.getCompanyId() == null ? Mono.empty() : companies.company(initial.getCompanyId(), true))
                                    .then(standardSource.lock(project, initial.getCompanyId(), Set.of(initial.getId())))
                                    .then(standardSource.current(project, initial.getId(), initial.getCompanyId())))
                            .flatMap(standard -> {
                                if (!parkingStandard(standard)
                                        || !Objects.equals(input.subjectId(), standard.getSubjectId())
                                        || !standard.getBillingMethod().equals("PARKING_" + row.getKind())
                                        || input.unitPrice() == null || standard.getPrice().compareTo(input.unitPrice()) != 0
                                        || (standard.getExecuteDate() != null && standard.getExecuteDate().compareTo(row.getStartsOn()) > 0)
                                        || (standard.getCancelDate() != null && standard.getCancelDate()
                                                .compareTo(Objects.requireNonNullElse(row.getEndsOn(), row.getStartsOn())) < 0))
                                    return Mono.error(error("parking_standard", 409));
                                row.setUnitPrice(standard.getPrice());
                                row.setAmount(ParkingRules.amount(input.kind(), standard.getPrice(), row.getMonths(), row.getParkingMinutes()));
                                return TenantHolder.currentId().defaultIfEmpty("")
                                        .flatMap(tenant -> {
                                            var bill = ParkingBills.create(row, standard, tenant, house, customer, control, auth, day);
                                            row.setReceivableId(bill.getId());
                                            row.setBillNo(bill.getBillNo());
                                            return bookings.insert(row).then(bills.insert(bill)).then(logs.insert(ParkingBills.log(bill, auth)))
                                                    .thenReturn(view(row, bill));
                                        });
                            });
                });
    }

    @Transactional
    public Mono<ParkingChangeEntity> change(String project, String id, Action action, ChangeInput input) {
        return authorized(project, id, CrudAssetPermission.save).then(scope.authenticated()).flatMap(auth -> {
            if (input == null || input.version() == null) throw error("parking_input", 400);
            var requestId = requestId(input.requestId());
            var fingerprint = DigestUtils.sha256Hex(JSON.toJSONString(List.of(id, action, input)));
            var replay = changes.createQuery().where("id", requestId).and("projectId", project)
                    .fetchOne().map(saved -> { requireMatch(saved.getFingerprint(), fingerprint); return saved; });
            return periods.inOpenPeriod(project, today(), replay, () -> find(project, id)
                    .switchIfEmpty(Mono.error(error("parking_missing", 404)))
                    .flatMap(row -> inspect(row, CrudAssetPermission.save).flatMap(check ->
                            commit(row, check, action, input, requestId, fingerprint, auth))));
        });
    }

    private Mono<ParkingChangeEntity> commit(ParkingBookingEntity row, Inspection check, Action action,
            ChangeInput input, String requestId, String fingerprint, Authentication auth) {
        if (!Objects.equals(row.getVersion(), input.version())) throw error("parking_changed", 409);
        requireMatch(check.fingerprint(), input.inspection());
        if (check.blocked() || action == Action.TERMINATION && check.due().signum() > 0)
            throw error("parking_debt", 409);
        boolean transfer = action == Action.TRANSFER;
        var change = new ParkingChangeEntity();
        change.setId(requestId);
        InvoiceCompanyService.init(change, auth);
        change.setProjectId(row.getProjectId());
        change.setSpaceId(row.getSpaceId());
        change.setBookingId(row.getId());
        change.setCustomerName(row.getCustomerName());
        change.setPlate(row.getPlate());
        change.setKind(action.name());
        change.setGarage(row.getGarage());
        change.setSlot(row.getSlot());
        change.setGarageId(row.getGarageId());
        change.setSlotId(row.getSlotId());
        change.setTargetGarageId(transfer ? text(input.targetGarageId(), 64) : null);
        change.setTargetSlotId(transfer ? text(input.targetSlotId(), 64) : null);
        change.setReleaseOriginal(!transfer || !Boolean.FALSE.equals(input.releaseOriginal()));
        change.setReason(optional(input.reason(), 240));
        change.setFingerprint(fingerprint);
        var related = check.bookings().stream().map(Booking::row).toList();
        var ids = related.stream().map(ParkingBookingEntity::getId).toList();
        if (transfer && sameSlot(row, change.getTargetGarageId(), change.getTargetSlotId()))
            throw error("parking_target", 400);
        if (!change.isReleaseOriginal())
            change.setRetainThrough(related.stream().map(item -> until(item.getEndsOn())).max(String::compareTo).orElseThrow());
        var day = today().toString();
        Mono<Void> checkTarget = transfer ? option(row.getProjectId(), null, change.getTargetGarageId())
                .doOnNext(garage -> change.setTargetGarage(garage.name()))
                .flatMap(garage -> option(row.getProjectId(), garage.id(), change.getTargetSlotId()))
                .doOnNext(slot -> change.setTargetSlot(slot.name()))
                .thenMany(Flux.fromIterable(related)).concatMap(item ->
                checkAvailability(item, change.getTargetGarageId(), change.getTargetSlotId(),
                        item.getStartsOn().compareTo(day) > 0 ? item.getStartsOn() : day, item.getEndsOn(), ids)).then() : Mono.empty();
        Mono<Void> releaseRetained = transfer ? Mono.empty() : changes.createUpdate()
                .where("projectId", row.getProjectId()).and("kind", Action.TRANSFER.name())
                .and("releaseOriginal", false).and("retainThrough", "gte", day).in("bookingId", ids)
                .setNull("retainThrough").execute().then();
        return checkTarget.thenMany(Flux.fromIterable(related).concatMap(item -> {
            var update = bookings.createUpdate().where("projectId", row.getProjectId())
                    .and("id", item.getId()).and("version", item.getVersion())
                    .set("version", item.getVersion() + 1)
                    .set("modifyTime", change.getCreateTime()).set("modifierId", change.getModifierId())
                    .set("modifierName", change.getModifierName());
            if (transfer) update.set("garage", change.getTargetGarage()).set("slot", change.getTargetSlot())
                    .set("garageId", change.getTargetGarageId()).set("slotId", change.getTargetSlotId());
            else update.set("terminatedOn", day);
            return update.execute().flatMap(SubjectService::changed);
        })).then(releaseRetained).then(changes.insert(change)).thenReturn(change);
    }

    private Mono<Inspection> inspect(ParkingBookingEntity row, CrudAssetPermission permission) {
        var day = today().toString();
        if (row.getSlot() == null || row.getTerminatedOn() != null || row.getStartsOn().compareTo(day) > 0
                || until(row.getEndsOn()).compareTo(day) < 0) return Mono.error(error("parking_inactive", 409));
        return bookings.createQuery().where("projectId", row.getProjectId()).and("deleted", false)
                .and("plate", row.getPlate()).and("customerId", row.getCustomerId())
                .and("garageId", row.getGarageId()).and("slotId", row.getSlotId()).isNull("terminatedOn")
                .fetch().filter(item -> until(item.getEndsOn()).compareTo(day) >= 0)
                .concatMap(item -> permit(item, permission))
                .sort(Comparator.comparing(ParkingBookingEntity::getId)).collectList()
                .flatMap(this::views).map(rows -> {
                    var current = rows.stream().filter(item -> item.row().getId().equals(row.getId()))
                            .findFirst().orElseThrow(() -> error("parking_missing", 404));
                    var due = rows.stream().map(Booking::due).reduce(BigDecimal.ZERO, BigDecimal::add);
                    var paid = rows.stream().map(Booking::paid).reduce(BigDecimal.ZERO, BigDecimal::add);
                    var fingerprint = DigestUtils.sha256Hex(JSON.toJSONString(rows.stream().map(item -> List.of(
                            item.row().getId(), item.row().getVersion(), item.due().toPlainString(),
                            item.paid().toPlainString(), item.paymentState())).toList()));
                    return new Inspection(rows, due, paid, !current.changeable() || rows.stream()
                            .anyMatch(item -> Set.of("CANCELLED", "SPLIT").contains(item.paymentState())), fingerprint);
                });
    }

    private Mono<Void> checkAvailability(ParkingBookingEntity row, String garage, String slot,
            String from, String end, List<String> except) {
        if (slot == null) return Mono.empty();
        var query = bookings.createQuery().where("projectId", row.getProjectId()).and("deleted", false)
                .isNull("terminatedOn").and("startsOn", "lte", until(end))
                .accept(SqlTerm.of("(plate=? or (garage_id=? and slot_id=?))", row.getPlate(), garage, slot));
        Mono<Boolean> conflict = query.fetch()
                .any(item -> item.getSlot() != null && !except.contains(item.getId())
                        && until(item.getEndsOn()).compareTo(from) >= 0
                        && (item.getPlate().equals(row.getPlate()) || sameSlot(item, garage, slot)));
        return conflict.flatMap(found -> {
            if (found) return Mono.error(error("parking_occupied", 409));
            return changes.createQuery().where("projectId", row.getProjectId()).and("deleted", false)
                    .and("garageId", garage).and("slotId", slot).and("kind", "TRANSFER")
                    .and("releaseOriginal", false).and("retainThrough", "gte", from)
                    .fetchOne().flatMap(item -> Mono.<Void>error(error("parking_occupied", 409))).then();
        });
    }

    private Mono<List<Booking>> views(List<ParkingBookingEntity> rows) {
        var ids = rows.stream().map(ParkingBookingEntity::getReceivableId).filter(Objects::nonNull).toList();
        if (ids.isEmpty()) return Mono.just(rows.stream().map(row -> view(row, null)).toList());
        return bills.createQuery().where("projectId", rows.get(0).getProjectId()).and("deleted", false)
                .in("id", ids).fetch().collectMap(ReceivableEntity::getId)
                .map(found -> rows.stream().map(row -> row.getReceivableId() == null ? view(row, null)
                        : view(row, found.get(row.getReceivableId()))).toList());
    }

    private static Booking view(ParkingBookingEntity row, ReceivableEntity bill) {
        var paid = bill == null ? BigDecimal.ZERO : Objects.requireNonNullElse(bill.getPaidAmount(), BigDecimal.ZERO);
        var due = bill == null ? BigDecimal.ZERO : Objects.requireNonNullElse(bill.getArrears(), BigDecimal.ZERO);
        boolean settled = bill == null ? row.getReceivableId() == null : due.signum() == 0;
        String payment = bill == null && !settled ? "CANCELLED" : bill != null && Boolean.TRUE.equals(bill.getSplit())
                ? "SPLIT" : settled ? "SETTLED" : paid.signum() > 0 ? "PARTIAL" : "UNPAID";
        var day = today().toString();
        String vehicle = row.getTerminatedOn() != null ? "TERMINATED" : until(row.getEndsOn()).compareTo(day) < 0 ? "EXPIRED"
                : row.getStartsOn().compareTo(day) > 0 ? "SCHEDULED" : payment.equals("SETTLED") ? "ACTIVE" : "PENDING";
        return new Booking(row, payment, vehicle, bill != null && due.signum() > 0
                && "APPROVED".equals(bill.getReviewState()) && !Boolean.TRUE.equals(bill.getSplit())
                && !Boolean.TRUE.equals(bill.getFrozen()) && !Boolean.TRUE.equals(bill.getPaymentLocked())
                && !Boolean.TRUE.equals(bill.getBankCollectionLocked()) && !Boolean.TRUE.equals(bill.getChargeLocked())
                && !Boolean.TRUE.equals(bill.getDiscountLocked())
                && Objects.requireNonNullElse(bill.getPaymentOccupiedAmount(), BigDecimal.ZERO).signum() <= 0,
                row.getSlot() != null && "ACTIVE".equals(vehicle), paid, due);
    }

    private Mono<ParkingBookingEntity> authorized(String project, String id, CrudAssetPermission permission) {
        return scope.project(project, permission).then(Mono.defer(() -> find(project, id)))
                .switchIfEmpty(Mono.error(error("parking_missing", 404))).flatMap(row -> permit(row, permission));
    }

    private Mono<ParkingBookingEntity> find(String project, String id) {
        return bookings.createQuery().where("id", id).and("projectId", project).and("deleted", false).fetchOne();
    }

    private Mono<ParkingBookingEntity> permit(ParkingBookingEntity row, CrudAssetPermission permission) {
        return AssetsHolder.assertPermission(SPACE, row.getSpaceId(), permission).thenReturn(row);
    }

    private static QueryParamEntity page(String project, QueryParamEntity input) {
        var query = SubjectService.page(input);
        query.setForUpdate(false);
        query.toNestQuery(w -> w.and("projectId", project).and("deleted", false));
        if (query.getSorts().isEmpty()) query.toQuery().orderByDesc("createTime").orderByDesc("id");
        return query;
    }

    private static ParkingBookingEntity draft(String project, BookingInput input) {
        if (input == null || input.kind() == null) throw error("parking_input", 400);
        var row = new ParkingBookingEntity();
        row.setId(requestId(input.requestId()));
        row.setProjectId(project);
        row.setSpaceId(text(input.spaceId(), 64));
        row.setPhone(text(input.phone(), 32));
        row.setGarageId(text(input.garageId(), 64));
        row.setColor(optional(input.color(), 24));
        row.setModel(optional(input.model(), 80));
        row.setKind(input.kind().name());
        if (input.kind() == ParkingRules.Kind.TEMPORARY) {
            try {
                row.setParkingMinutes(ParkingRules.minutes(input.enteredAt(), input.exitedAt()));
            } catch (IllegalArgumentException | java.time.DateTimeException e) {
                throw error("parking_interval", 400);
            }
            row.setEnteredAt(input.enteredAt());
            row.setExitedAt(input.exitedAt());
            row.setStartsOn(input.enteredAt().substring(0, 10));
            row.setEndsOn(input.exitedAt().substring(0, 10));
        } else {
            var start = input.startsOn();
            if (start == null || start.getYear() < 1900 || start.getYear() > 9900) throw error("parking_input", 400);
            row.setStartsOn(start.toString());
            row.setSlotId(text(input.slotId(), 64));
        }
        try {
            row.setPlate(ParkingRules.plate(input.plate()));
            if (input.kind() == ParkingRules.Kind.MONTHLY) {
                row.setEndsOn(ParkingRules.monthlyEnd(input.startsOn(), input.months()).toString());
                row.setMonths(input.months());
            }
        } catch (IllegalArgumentException e) {
            throw error("parking_input", 400);
        }
        row.setFingerprint(DigestUtils.sha256Hex(JSON.toJSONString(input)));
        return row;
    }

    private static String requestId(String value) {
        if (value == null || !value.matches("[a-f0-9]{32}")) throw error("parking_input", 400);
        return value;
    }

    private static void requireMatch(String stored, String expected) {
        if (!Objects.equals(stored, expected)) throw error("parking_changed", 409);
    }

    private static boolean parkingStandard(StandardEntity standard) {
        return ParkingBillingMode.CODES.contains(standard.getBillingMethod())
                && standard.getPrice() != null && standard.getPrice().signum() > 0
                && ParkingBillingMode.valueOf(standard.getBillingMethod()).formula()
                        .formulaExpression().equals(standard.getFormulaExpression());
    }

    private static String text(String value, int length) {
        var text = optional(value, length);
        if (text == null) throw error("parking_input", 400);
        return text;
    }

    private static String optional(String value, int length) {
        if (value == null || value.isBlank()) return null;
        if (value.strip().length() > length) throw error("parking_input", 400);
        return value.strip();
    }

    private static String until(String date) {
        return Objects.requireNonNullElse(date, UNLIMITED);
    }

    private static boolean sameSlot(ParkingBookingEntity row, String garage, String slot) {
        return Objects.equals(row.getGarageId(), garage) && Objects.equals(row.getSlotId(), slot);
    }
}
