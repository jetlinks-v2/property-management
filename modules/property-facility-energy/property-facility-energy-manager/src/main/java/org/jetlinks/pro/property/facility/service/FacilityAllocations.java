package org.jetlinks.pro.property.facility.service;

import static org.jetlinks.pro.property.facility.service.FacilityScope.require;

import java.time.Duration;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.*;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.exception.NotFoundException;
import org.hswebframework.web.exception.BusinessException;
import org.hswebframework.web.i18n.LocaleUtils;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.facility.entity.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.*;

/** 来源设备由 Cloud SDK 裁剪，项目写入由目录与 AssetsHolder 校验；目录本身不是可执行业务的资产。 */
@Service
@RequiredArgsConstructor
public class FacilityAllocations {
  private static final int CLOUD_BATCH_SIZE = 100;
  public static final int CATALOG_LIMIT = 20000;

  public record Cursor(long createTime, String id) {
    static Cursor at(DeviceAllocationEntity row) {
      return new Cursor(row.getCreateTime(), row.getId());
    }
  }

  public record Slice(List<DeviceAllocationEntity> data, Cursor nextCursor) {}
  public record ImportRow(int rowNumber, FacilityDevices.Allocation allocation) {}
  private record Prepared(ImportRow input, DeviceAllocationEntity row, PropertyOrganizationInfo project) {}

  private final DeviceAllocationStore store;
  private final DeviceStore devices;
  private final FacilityCloud cloud;
  private final FacilityDirectory directory;
  private final FacilityScope scope;
  private final FacilityRecords records;
  private final FacilityDeviceMoves moves;
  private final MappingStore mappings;

  public Mono<List<FacilitySync.Source>> sources() {
    // 应用授权的来源与业务目标项目分离；null 表示来源快照不声明项目归属。
    return cloud.snapshot(null)
      .map(rows -> List.of(new FacilitySync.Source(null, null, rows)))
      .timeout(Duration.ofMinutes(8))
      .doOnNext(rows -> require(sourceIds(rows).size() <= CATALOG_LIMIT, "too_many"));
  }

  static Set<String> sourceIds(List<FacilitySync.Source> sources) {
    var ids = new HashSet<String>();
    for (var source : sources) for (var device : source.devices()) ids.add(device.getId());
    return ids;
  }

  public Mono<Integer> refresh() {
    return refreshRows().count().map(Long::intValue);
  }

  public Mono<List<DeviceAllocationEntity>> template() {
    return refreshRows().buffer(CLOUD_BATCH_SIZE).concatMap(this::withAssets).collectList();
  }

  private Flux<DeviceAllocationEntity> refreshRows() {
    // Obtain a complete, successful snapshot before any catalog write. Refresh never removes assets.
    return sources().flatMapMany(sources -> scope.current().flatMapMany(context -> {
      var visible = new LinkedHashMap<String, org.jetlinks.sdk.server.device.DeviceInfo>();
      for (var source : sources) for (var device : source.devices()) visible.put(device.getId(), device);
      return Flux.fromIterable(visible.values()).concatMap(source -> {
        String id = FacilityRecords.stableId(context.tenantId(), context.applicationId(), source.getId());
        return store.findById(id).flatMap(row -> {
          if (Objects.equals(row.getName(), source.getName()) && Objects.equals(row.getProductName(), source.getProductName())) return Mono.just(row);
          long version = row.getVersion();
          row.setName(source.getName()); row.setProductName(source.getProductName());
          return records.update(store, row, version, FacilityRecords.nullFields(row, "name", "productName"));
        }).switchIfEmpty(Mono.defer(() -> devices.findById(id)
          .map(old -> imported(context, source, old))
          .defaultIfEmpty(imported(context, source, null))
          .flatMap(row -> store.insert(row).thenReturn(row))));
      });
    }));
  }

  static DeviceAllocationEntity imported(FacilityContext context, org.jetlinks.sdk.server.device.DeviceInfo source, DeviceEntity old) {
    var row = FacilityScope.initialize(new DeviceAllocationEntity(), context);
    row.setId(FacilityRecords.stableId(context.tenantId(), context.applicationId(), source.getId()));
    row.setCloudDeviceId(source.getId()); row.setName(source.getName()); row.setProductName(source.getProductName());
    // Released confirmed allocations are retained. An old guessed project is not an explicit allocation.
    if (old != null && !Boolean.TRUE.equals(old.getDeleted()) && Boolean.TRUE.equals(old.getProjectConfirmed())) {
      row.setProjectId(old.getProjectId()); row.setOrganizationId(old.getOrganizationId()); row.setProjectName(old.getProjectName());
      row.setProjectConfirmed(true); row.setAllocationSince(old.getAllocationSince());
    }
    return row;
  }

  public Mono<PagerResult<DeviceAllocationEntity>> query(QueryParamEntity query) {
    query.setPaging(true); query.setPageSize(Math.min(100, Math.max(1, query.getPageSize())));
    return Mono.zip(sources(), scope.current()).flatMap(tuple -> {
      var context = tuple.getT2();
      var ids = sourceIds(tuple.getT1()).stream()
        .map(id -> FacilityRecords.stableId(context.tenantId(), context.applicationId(), id)).toList();
      if (ids.isEmpty()) return Mono.just(PagerResult.of(0, List.<DeviceAllocationEntity>of(), query));
      // 配置目录按 Cloud 来源授权；项目仅作为显式筛选，不因未归属或旧项目不在候选中隐藏设备。
      // 重新分配与同步仍分别校验原/新项目的 AssetsHolder 写权限。
      return store.createQuery().where("tenantId", context.tenantId()).and("applicationId", context.applicationId())
        .and("deleted", false).in("id", ids).fetch()
        .map(DeviceAllocationEntity::getId).collectList().flatMap(allowed -> {
          if (allowed.isEmpty()) return Mono.just(PagerResult.of(0, List.<DeviceAllocationEntity>of(), query));
          var scoped = FacilityScope.applicationQuery(query, context).toNestQuery().in("id", allowed).getParam();
          return store.queryPager(scoped).flatMap(page -> withAssets(page.getData())
            .then(Mono.just(page)));
        });
    });
  }

  public Flux<DeviceAllocationEntity> configured(String projectId) {
    return scope.current().flatMapMany(context -> store.createQuery()
      .where("tenantId", context.tenantId()).and("applicationId", context.applicationId())
      .and("deleted", false).and("projectConfirmed", true).and("projectId", projectId).fetch());
  }

  public Mono<Slice> slice(QueryParamEntity query, Cursor after) {
    require(after == null || after.createTime() >= 0 && after.id() != null
      && !after.id().isBlank() && after.id().length() <= 256, "invalid_device_catalog_cursor");
    int size = Math.min(CLOUD_BATCH_SIZE, Math.max(1, query.getPageSize()));
    return scope.current().flatMapMany(context -> visibleCandidates(FacilityScope.applicationQuery(query, context), after))
      .take(size + 1L).collectList().flatMap(found -> {
        var rows = List.copyOf(found.subList(0, Math.min(size, found.size())));
        var next = found.size() > size ? Cursor.at(rows.get(rows.size() - 1)) : null;
        if (rows.isEmpty()) return Mono.just(new Slice(rows, null));
        return withAssets(rows).then(Mono.fromSupplier(() -> new Slice(rows, next)));
      });
  }

  private Flux<DeviceAllocationEntity> withAssets(List<DeviceAllocationEntity> rows) {
    if (rows.isEmpty()) return Flux.empty();
    return devices.createQuery().in("id", rows.stream().map(DeviceAllocationEntity::getId).toList())
      .and("deleted", false).fetch().collectMap(DeviceEntity::getId).flatMapIterable(assets -> {
        for (var row : rows) {
          var asset = assets.get(row.getId());
          if (asset != null) {
            row.setAssetProjectId(asset.getProjectId());
            row.setAssetMeterType(asset.getMeterType());
          }
        }
        return rows;
      });
  }

  private Flux<DeviceAllocationEntity> visibleCandidates(QueryParamEntity scoped, Cursor after) {
    return Flux.defer(() -> {
      var query = scoped.clone().doNotSort().toNestQuery();
      if (after != null) {
        query.nest().lt("createTime", after.createTime())
          .orNest().is("createTime", after.createTime()).lt("id", after.id()).end().end();
      }
      var page = query.orderByDesc("createTime").orderByDesc("id").doPaging(0, CLOUD_BATCH_SIZE).getParam();
      return store.createQuery().setParam(page).fetch().collectList().flatMapMany(batch -> {
        if (batch.isEmpty()) return Flux.empty();
        var ids = batch.stream().map(DeviceAllocationEntity::getCloudDeviceId)
          .collect(java.util.stream.Collectors.toSet());
        var visible = cloud.boundDeviceIds(ids).flatMapMany(allowed -> Flux.fromIterable(batch)
          .filter(row -> allowed.contains(row.getCloudDeviceId())));
        // The cursor returned to the caller stays on the last displayed row, including when this batch has more matches.
        return batch.size() < CLOUD_BATCH_SIZE ? visible : visible.concatWith(
          Flux.defer(() -> visibleCandidates(scoped, Cursor.at(batch.get(batch.size() - 1)))));
      });
    });
  }

  @Transactional
  public Mono<List<DeviceAllocationEntity>> save(List<FacilityDevices.Allocation> inputs) {
    require(inputs != null && !inputs.isEmpty() && inputs.size() <= 200, "too_many");
    for (var input : inputs) validateInput(input);
    return saveRows(inputs.stream().map(input -> new ImportRow(0, input)).toList()).collectList();
  }

  @Transactional
  public Mono<Long> importAllocations(List<ImportRow> inputs) {
    require(inputs != null && !inputs.isEmpty() && inputs.size() <= CATALOG_LIMIT, "too_many");
    require(inputs.stream().allMatch(row -> row != null && row.rowNumber() >= 2), "invalid_import");
    return saveRows(inputs).count();
  }

  private static void validateInput(FacilityDevices.Allocation input) {
    require(input != null && input.id() != null && !input.id().isBlank() && input.version() >= 0 &&
      input.projectId() != null && !input.projectId().isBlank(), "invalid_import");
    if (input.meterType() != null) DeviceAllocationRules.type(input.meterType());
  }

  private Flux<DeviceAllocationEntity> saveRows(List<ImportRow> inputs) {
    return scope.current().flatMapMany(context -> Flux.defer(() -> {
      var seen = new HashSet<String>();
      var projects = new HashMap<String, Mono<PropertyOrganizationInfo>>();
      return Flux.fromIterable(inputs).concatMap(item -> atRow(item, () -> {
        var input = item.allocation();
        validateInput(input);
        require(seen.add(input.id()), "allocation_duplicate");
        return store.findById(input.id())
        .switchIfEmpty(Mono.error(new NotFoundException()))
        .doOnNext(row -> {
          if (!context.tenantId().equals(row.getTenantId()) || !context.applicationId().equals(row.getApplicationId()) ||
              Boolean.TRUE.equals(row.getDeleted()) || row.getCloudDeviceId() == null) throw new AccessDenyException();
          require(row.getVersion() == input.version(), "conflict");
        });
      }).map(row -> Map.entry(item, row))).buffer(CLOUD_BATCH_SIZE)
        .concatMap(batch -> cloud.boundDeviceIds(batch.stream().map(entry -> entry.getValue().getCloudDeviceId())
          .collect(java.util.stream.Collectors.toSet())).flatMapMany(allowed -> Flux.fromIterable(batch)
          .concatMap(entry -> atRow(entry.getKey(), () -> {
            var row = entry.getValue();
            var item = entry.getKey();
            if (!allowed.contains(row.getCloudDeviceId())) throw new AccessDenyException();
            return projects.computeIfAbsent(item.allocation().projectId(), id -> directory.project(id)
                .flatMap(project -> records.assertOrganization(project.getOrganizationId(), CrudAssetPermission.save).thenReturn(project)).cache())
              .flatMap(project -> devices.findById(row.getId())
                .flatMap(asset -> moves.validate(asset, project.getId())
                  .then(Mono.defer(() -> records.assertPreviousOrganization(row.getOrganizationId())))
                  .thenReturn(true))
                .switchIfEmpty(Mono.defer(() -> (row.getProjectId() == null ? Mono.<Void>empty()
                  : records.assertProject(row.getProjectId(), CrudAssetPermission.save)).thenReturn(true)))
                .then(Mono.defer(() -> validateMeterType(row, project.getId(), item.allocation().meterType())))
                .thenReturn(new Prepared(item, row, project)));
          }))))
        .collectList()
        .flatMapIterable(batch -> batch)
        .concatMap(prepared -> atRow(prepared.input(), () -> persist(prepared)));
    }));
  }

  Mono<Void> validateMeterType(DeviceAllocationEntity row, String projectId, String meterType) {
    if (meterType == null) return Mono.empty();
    return mappings.createQuery().where("tenantId", row.getTenantId()).and("applicationId", row.getApplicationId())
      .and("deviceId", row.getId()).and("projectId", projectId).and("deleted", false)
      .and("enabled", true).not("energyType", meterType).count()
      .doOnNext(count -> require(count == 0, "allocation_meter_mapping")).then();
  }

  private Mono<DeviceAllocationEntity> persist(Prepared prepared) {
    var row = prepared.row();
    var project = prepared.project();
    var input = prepared.input().allocation();
    boolean changed = !Objects.equals(row.getProjectId(), project.getId()) ||
      input.meterType() != null && !Objects.equals(row.getMeterType(), input.meterType());
    row.setProjectId(project.getId()); row.setOrganizationId(project.getOrganizationId()); row.setProjectName(project.getName());
    if (input.meterType() != null) row.setMeterType(input.meterType());
    row.setProjectConfirmed(true);
    if (changed || row.getAllocationSince() == null) row.setAllocationSince(System.currentTimeMillis());
    return records.update(store, row, input.version());
  }

  private static <T> Mono<T> atRow(ImportRow item, java.util.function.Supplier<Mono<T>> operation) {
    var result = Mono.defer(operation);
    if (item.rowNumber() == 0) return result;
    return result.onErrorResume(error -> {
      if (error instanceof AccessDenyException) return Mono.error(
        new BusinessException.NoStackTrace("error.facility.allocation_import_forbidden",
          "error.facility.allocation_import_forbidden", 403, item.rowNumber()));
      if (error instanceof NotFoundException) return Mono.error(
        new BusinessException.NoStackTrace("error.facility.allocation_import_missing",
          "error.facility.allocation_import_missing", 404, item.rowNumber()));
      if (error instanceof BusinessException business)
        return LocaleUtils.resolveThrowable(business, (cause, message) ->
          new BusinessException.NoStackTrace("error.facility.allocation_import_row",
            "error.facility.allocation_import_row", business.getStatus(), item.rowNumber(), message)).flatMap(Mono::error);
      return Mono.error(error);
    });
  }
}
