package org.jetlinks.pro.property.base.service;

import static org.jetlinks.pro.property.base.service.ArchiveScope.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.archive.PropertyParkingOption;
import org.jetlinks.pro.property.base.entity.*;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.*;

/** 房间、车位和公区共用档案，写入字段由授权空间的实际分类决定。 */
@Service
@RequiredArgsConstructor
public class PropertyHouseService {
    private static final Set<String> FIELDS =
            Set.of(
                    "id",
                    "spaceId",
                    "name",
                    "fullName",
                    "projectId",
                    "completed",
                    "houseType",
                    "houseState",
                    "billingArea",
                    "buildingArea",
                    "insideArea",
                    "modifyTime");
    private final ArchiveScope scope;
    private final SaasArchiveDictionary dictionaries;
    private final ReactiveRepository<PropertyHouseEntity, String> houses;
    private final ReactiveRepository<PropertyCustomerRelationshipEntity, String> relationships;

    /** 汇总所有可见层级，包括未完善和非末级资料。 */
    @Transactional(
            readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Mono<org.jetlinks.pro.property.base.archive.PropertyHouseSummary> summary(
            List<String> ids) {
        if (ids == null
                || ids.isEmpty()
                || ids.size() > 100
                || ids.stream().anyMatch(id -> id == null || id.isBlank() || id.length() > 64))
            return Mono.error(error("invalid_query", 400));
        return reactor.core.publisher.Flux.fromIterable(new LinkedHashSet<>(ids))
                .concatMap(id -> all(id, null))
                .flatMapIterable(rows -> rows)
                .collectList()
                .flatMap(
                        rows ->
                                dictionaries
                                        .items("house-state")
                                        .map(items -> HouseSummaryRules.summarize(rows, items)));
    }

    public Mono<PagerResult<HouseView>> query(
            String projectId, String spaceId, QueryParamEntity query) {
        return all(projectId, spaceId).map(rows -> ArchiveQuery.page(rows, query, FIELDS));
    }

    public Mono<List<HouseView>> export(String projectId, String spaceId, QueryParamEntity query) {
        return all(projectId, spaceId).map(rows -> ArchiveQuery.filter(rows, query, FIELDS));
    }

    public Mono<PagerResult<HouseView>> queryArchive(
            String projectId, String spaceId, QueryParamEntity query) {
        return archiveSpaces(projectId, spaceId).map(rows -> ArchiveQuery.page(rows, query, FIELDS));
    }

    public Mono<List<HouseView>> exportArchive(String projectId, String spaceId, QueryParamEntity query) {
        return archiveSpaces(projectId, spaceId).map(rows -> ArchiveQuery.filter(rows, query, FIELDS));
    }

    // 列表、导出与单条保存共用空间范围，Excel 导入按相同空间类型校验。
    private Mono<List<HouseView>> archiveSpaces(String projectId, String spaceId) {
        return scope.spaces(projectId, spaceId, CrudAssetPermission.read)
                .flatMap(nodes -> loadViews(projectId, nodes.stream()
                        .filter(PropertyHouseService::isArchiveSpace)
                        .toList()));
    }

    /** 车位归属于最近的车场，可跨楼层查询，无需先完善档案。 */
    public Mono<List<PropertyParkingOption>> parkingOptions(String projectId, String garageId) {
        if (garageId != null && garageId.isBlank()) return Mono.error(error("invalid_query", 400));
        return scope.spaces(projectId, garageId, CrudAssetPermission.read).map(nodes -> {
            var byId = new HashMap<String, PropertySpaceEntity>();
            nodes.forEach(node -> byId.put(node.getId(), node));
            if (garageId != null && !isGarage(byId.get(garageId))) return List.of();
            return nodes.stream()
                    .filter(node -> garageId == null ? isGarage(node)
                            : isParkingSpace(node) && belongsToGarage(node, garageId, byId))
                    .map(node -> new PropertyParkingOption(node.getId(), node.getName(), node.getFullName()))
                    .sorted(Comparator.comparing(PropertyParkingOption::fullName).thenComparing(PropertyParkingOption::id))
                    .toList();
        });
    }

    private static boolean isGarage(PropertySpaceEntity node) {
        return node != null && "space-parking-area".equals(node.getSpaceKind());
    }

    private static boolean isParkingSpace(PropertySpaceEntity node) {
        return "space-parking-space".equals(node.getSpaceKind());
    }

    private static boolean belongsToGarage(PropertySpaceEntity slot, String garageId,
                                           Map<String, PropertySpaceEntity> byId) {
        var seen = new HashSet<String>();
        var parent = byId.get(slot.getParentId());
        while (parent != null && seen.add(parent.getId())) {
            if (isGarage(parent)) return garageId.equals(parent.getId());
            parent = byId.get(parent.getParentId());
        }
        return false;
    }

    public Mono<HouseView> detail(String projectId, String spaceId) {
        return scope.space(projectId, spaceId, CrudAssetPermission.read)
                .flatMap(
                        node ->
                                houses.findById(spaceId)
                                        .map(Optional::of)
                                        .defaultIfEmpty(Optional.empty())
                                        .map(row -> view(projectId, node, row.orElse(null))));
    }

    public Mono<PropertyHouseEntity> requireCompleted(
            String projectId, String spaceId, CrudAssetPermission permission) {
        return scope.space(projectId, spaceId, permission)
                .then(houses.findById(spaceId))
                .filter(
                        e ->
                                projectId.equals(e.getProjectId())
                                        && !Boolean.TRUE.equals(e.getDeleted()))
                .switchIfEmpty(Mono.error(error("house_incomplete", 409)));
    }

    private Mono<List<HouseView>> all(String projectId, String spaceId) {
        return scope.spaces(projectId, spaceId, CrudAssetPermission.read)
                .flatMap(nodes -> loadViews(projectId, nodes));
    }

    private Mono<List<HouseView>> loadViews(String projectId, List<PropertySpaceEntity> selected) {
        if (selected.isEmpty()) return Mono.just(List.of());
        return houses.createQuery()
                .in("id", selected.stream().map(PropertySpaceEntity::getId).toList())
                .fetch()
                .collectMap(PropertyHouseEntity::getId)
                .map(byId -> selected.stream()
                        .map(node -> view(projectId, node, byId.get(node.getId())))
                        .toList());
    }

    @Transactional
    public Mono<HouseView> save(String projectId, String spaceId, HouseWrite input) {
        // 接口校验物业档案保存权限，空间仅用于确认归属，不修改平台空间本身。
        return scope.lock(projectId)
                .then(scope.space(projectId, spaceId, CrudAssetPermission.read)
                        .filter(PropertyHouseService::isArchiveSpace)
                        .switchIfEmpty(Mono.error(error("unsupported_space", 400))))
                .flatMap(
                        node ->
                                houses.findById(spaceId)
                                        .map(Optional::of)
                                        .defaultIfEmpty(Optional.empty())
                                        .flatMap(
                                                old ->
                                                        prepareHouse(
                                                                projectId,
                                                                node,
                                                                input,
                                                                old.orElse(null))));
    }

    private static boolean isRoom(PropertySpaceEntity node) {
        return "space-room".equals(node.getSpaceKind());
    }

    private static boolean isArchiveSpace(PropertySpaceEntity node) {
        return isRoom(node) || isParkingSpace(node)
                || "space-common-area".equals(node.getSpaceKind()) || "space-site".equals(node.getSpaceKind());
    }

    private Mono<HouseWrite> prepareImport(String projectId, HouseWrite row, Set<String> ids) {
        if (row == null || row.spaceId() == null || !ids.add(row.spaceId()))
            return Mono.error(error("import_duplicate", 400));
        return scope.space(projectId, row.spaceId(), CrudAssetPermission.read)
                .filter(PropertyHouseService::isArchiveSpace)
                .switchIfEmpty(Mono.error(error("unsupported_space", 400)))
                .flatMap(node -> {
                    var input = archiveInput(node, row);
                    validate(input);
                    return houses.findById(row.spaceId()).map(Optional::of).defaultIfEmpty(Optional.empty())
                            .flatMap(existing -> {
                                var old = existing.orElse(null);
                                if (old != null && !projectId.equals(old.getProjectId()))
                                    return Mono.error(error("house_project_conflict", 409));
                                if (old != null && !Boolean.TRUE.equals(old.getDeleted()))
                                    return Mono.error(error("house_already_completed", 409));
                                var prepared = new HouseWrite(old == null ? 0L : old.getVersion(),
                                        input.houseType(), input.houseState(), input.billingArea(),
                                        input.buildingArea(), input.insideArea(), null, input.remark(),
                                        row.spaceId(), input.parkingNature(), input.commonUse());
                                if (!isRoom(node)) return Mono.just(prepared);
                                return dictionaries.validateSelection("house-type", input.houseType(), null)
                                        .then(dictionaries.validateSelection("house-state", input.houseState(), null))
                                        .thenReturn(prepared);
                            });
                });
    }

    private Mono<HouseView> prepareHouse(
            String projectId, PropertySpaceEntity node, HouseWrite input, PropertyHouseEntity old) {
        PropertyDictionaryService.version(input.version());
        var data = archiveInput(node, input);
        validate(data);
        if (old != null && !projectId.equals(old.getProjectId()))
            return Mono.error(error("house_project_conflict", 409));
        if (input.version() != (old == null ? 0 : old.getVersion()))
            return Mono.error(error("version_conflict", 409));
        boolean existing = old != null && !Boolean.TRUE.equals(old.getDeleted());
        Mono<Void> selections = isRoom(node)
                ? dictionaries.validateSelection("house-type", data.houseType(), existing ? old.getHouseType() : null)
                        .then(dictionaries.validateSelection("house-state", data.houseState(),
                                existing ? old.getHouseState() : null)).then()
                : Mono.empty();
        return selections.then(scope.authenticated())
                .flatMap(auth -> persistHouse(auth, projectId, node, data, old));
    }

    private static HouseWrite archiveInput(PropertySpaceEntity node, HouseWrite input) {
        if (isRoom(node)) {
            return new HouseWrite(input.version(), input.houseType(), input.houseState(), input.billingArea(),
                    input.buildingArea(), input.insideArea(), null, input.remark(), node.getId());
        }
        boolean parking = isParkingSpace(node);
        String detail = parking ? input.parkingNature() : input.commonUse();
        if (detail == null || detail.isBlank() || detail.strip().length() > (parking ? 64 : 128))
            throw error(parking ? "parking_nature" : "common_use", 400);
        // 房态列为非空，非房间使用“不适用”标识，避免被统计成空置或入住。
        return new HouseWrite(input.version(), parking ? "parking" : "publicArea", "notApplicable",
                input.billingArea(), null, null, null, input.remark(), node.getId(),
                parking ? detail.strip() : null, parking ? null : detail.strip());
    }

    private Mono<HouseView> persistHouse(
            org.hswebframework.web.authorization.Authentication auth,
            String projectId,
            PropertySpaceEntity node,
            HouseWrite input,
            PropertyHouseEntity old) {
        var entity = new PropertyHouseEntity();
        entity.setId(node.getId());
        entity.setProjectId(projectId);
        entity.setRootId(node.getRootId());
        entity.setHouseType(input.houseType());
        entity.setHouseState(input.houseState());
        entity.setBillingArea(input.billingArea());
        entity.setBuildingArea(input.buildingArea());
        entity.setInsideArea(input.insideArea());
        entity.setDeliveryDate(input.deliveryDate());
        entity.setParkingNature(input.parkingNature());
        entity.setCommonUse(input.commonUse());
        entity.setRemark(input.remark());
        PropertyDictionaryService.init(entity, auth);
        entity.setVersion(input.version() + 1);
        if (old != null) entity.setCreateTime(old.getCreateTime());
        Mono<Void> write =
                old == null
                        ? houses.insert(entity).then()
                        : updateHouse(auth, entity, input.version());
        return write.thenReturn(view(projectId, node, entity));
    }

    private Mono<Void> updateHouse(
            org.hswebframework.web.authorization.Authentication auth,
            PropertyHouseEntity entity,
            long version) {
        var update =
                PropertyDictionaryService.audit(houses.createUpdate(), auth, version)
                        .set("houseType", entity.getHouseType())
                        .set("houseState", entity.getHouseState())
                        .set("billingArea", entity.getBillingArea())
                        .set("deleted", false)
                        .setNull("deletedTime");
        setNullable(update, "buildingArea", entity.getBuildingArea());
        setNullable(update, "insideArea", entity.getInsideArea());
        setNullable(update, "deliveryDate", entity.getDeliveryDate());
        setNullable(update, "parkingNature", entity.getParkingNature());
        setNullable(update, "commonUse", entity.getCommonUse());
        setNullable(update, "remark", entity.getRemark());
        return update.where("id", entity.getId())
                .and("projectId", entity.getProjectId())
                .and("version", version)
                .execute()
                .flatMap(n -> n == 1 ? Mono.empty() : Mono.error(error("version_conflict", 409)));
    }

    @Transactional
    public Mono<Void> delete(String projectId, String spaceId, long version) {
        return scope.lock(projectId)
                .then(requireCompleted(projectId, spaceId, CrudAssetPermission.read))
                .then(
                        relationships
                                .createQuery()
                                .where("projectId", projectId)
                                .and("spaceId", spaceId)
                                .and("deleted", false)
                                .isNull("endTime")
                                .count())
                .flatMap(
                        count ->
                                count > 0
                                        ? Mono.error(error("house_has_customers", 409))
                                        : scope.authenticated())
                .flatMap(
                        auth ->
                                PropertyDictionaryService.audit(
                                                houses.createUpdate()
                                                        .set("deleted", true)
                                                        .set(
                                                                "deletedTime",
                                                                System.currentTimeMillis()),
                                                auth,
                                                version)
                                        .where("id", spaceId)
                                        .and("projectId", projectId)
                                        .and("deleted", false)
                                        .and("version", version)
                                        .execute())
                .flatMap(n -> n == 1 ? Mono.empty() : Mono.error(error("version_conflict", 409)));
    }

    @Transactional
    public Mono<ImportResult> importRows(String projectId, List<HouseWrite> rows) {
        if (rows == null || rows.isEmpty()) return Mono.error(error("import_limit", 400));
        return Mono.defer(() -> {
            var ids = new HashSet<String>();
            return scope.lock(projectId)
                    .thenMany(Flux.range(0, rows.size())
                            .concatMap(i -> ImportValidation.at(i + 2,
                                    () -> prepareImport(projectId, rows.get(i), ids))))
                    .collectList()
                    .flatMapMany(prepared -> Flux.range(0, prepared.size())
                            .concatMap(i -> ImportValidation.at(i + 2,
                                    () -> save(projectId, prepared.get(i).spaceId(), prepared.get(i)))))
                    .then(Mono.just(new ImportResult(rows.size())));
        });
    }

    private static void setNullable(
            org.hswebframework.ezorm.rdb.mapping.ReactiveUpdate<PropertyHouseEntity> update,
            String field,
            Object value) {
        if (value == null) update.setNull(field);
        else update.set(field, value);
    }

    private static void validate(HouseWrite input) {
        area(input.billingArea(), true);
        area(input.buildingArea(), false);
        area(input.insideArea(), false);
        if (input.remark() != null && input.remark().length() > 2000)
            throw error("invalid_field", 400);
    }

    private static void area(BigDecimal value, boolean required) {
        if ((required && value == null)
                || (value != null
                        && (value.signum() < (required ? 1 : 0)
                                || value.stripTrailingZeros().scale() > 2
                                || value.precision() - value.scale() > 16)))
            throw error("invalid_area", 400);
    }

    private static HouseView view(
            String projectId, PropertySpaceEntity node, PropertyHouseEntity entity) {
        var view = new HouseView();
        boolean sameProject = entity != null && projectId.equals(entity.getProjectId());
        boolean completed = sameProject && !Boolean.TRUE.equals(entity.getDeleted());
        // 已清除的资料仅保留数据库历史，当前视图不回显；版本仍用于重新完善时的并发校验。
        if (completed) BeanUtils.copyProperties(entity, view);
        view.setId(node.getId());
        view.setSpaceId(node.getId());
        view.setParentId(node.getParentId());
        view.setRoom(isRoom(node));
        view.setSpaceKind(node.getSpaceKind());
        view.setProjectId(projectId);
        view.setName(node.getName());
        view.setFullName(node.getFullName());
        view.setSpaceTypeId(node.getSpaceTypeId());
        view.setSpaceTypeName(node.getSpaceTypeName());
        view.setSpaceLocation(node.getSpaceLocation());
        view.setSpaceSegments(node.getSpaceSegments());
        view.setVersion(entity == null ? 0L : entity.getVersion());
        view.setCompleted(completed);
        return view;
    }

    @Getter
    @Setter
    public static class HouseView extends PropertyHouseEntity {
        private String spaceId, name, fullName;
        @com.fasterxml.jackson.annotation.JsonIgnore private String parentId;
        private String spaceTypeId, spaceTypeName, spaceLocation;
        private java.util.List<PropertySpaceEntity.SpaceSegment> spaceSegments =
                java.util.List.of();
        private Boolean completed;
        private boolean room;
        private String spaceKind;
    }

    public record HouseWrite(
            Long version,
            String houseType,
            String houseState,
            BigDecimal billingArea,
            BigDecimal buildingArea,
            BigDecimal insideArea,
            Long deliveryDate,
            String remark,
            String spaceId,
            String parkingNature,
            String commonUse) {
        public HouseWrite(Long version, String houseType, String houseState, BigDecimal billingArea,
                          BigDecimal buildingArea, BigDecimal insideArea, Long deliveryDate,
                          String remark, String spaceId) {
            this(version, houseType, houseState, billingArea, buildingArea, insideArea, deliveryDate,
                    remark, spaceId, null, null);
        }
    }

    public record ImportResult(int count) {}
}
