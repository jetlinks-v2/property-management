package org.jetlinks.pro.smartpark.repair.service;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.executor.SqlRequests;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.ezorm.rdb.operator.DatabaseOperator;
import org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder;
import org.hswebframework.web.exception.BusinessException;
import org.hswebframework.web.exception.NotFoundException;
import org.hswebframework.web.id.IDGenerator;
import org.jetlinks.pro.assets.AssetBindManager;
import org.jetlinks.pro.assets.AssetBindRequest;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.smartpark.repair.asset.RepairAssetType;
import org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairLevelInitializationEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
public class RepairDefaultLevelService {
    private static final List<String> NAMES = List.of("一般", "紧急", "非常紧急");
    private static final List<String> COLORS = List.of("#1677FF", "#FA8C16", "#E5484D");

    private final RepairConfigurationService configurations;
    private final ReactiveRepository<RepairLevelInitializationEntity, String> initializations;
    private final DatabaseOperator database;
    private final AssetBindManager bindings;

    /** 项目来自已授权的目录。初始化记录、等级数据和资产绑定在同一事务内提交。 */
    @Transactional
    public Mono<Void> ensure(RepairContext context, PropertyOrganizationInfo project) {
        String projectId = project.getId();
        String id = initializationId(context, projectId);
        return initializations.findById(id).hasElement().flatMap(exists -> {
            if (exists) return Mono.empty();
            // 并发首读时等待抢先初始化的事务；失败回滚后，另一个请求可以接手。
            return database.sql().reactive().update(SqlRequests.of("""
                insert into sp_repair_level_initialization(id, application_id, business_project_id)
                values (?, ?, ?) on conflict do nothing
                """, id, context.applicationId(), projectId))
                .flatMap(count -> count == 0 ? Mono.empty() : seed(context, project));
        });
    }

    /** 排序写入和等级删除统一先锁项目，再操作等级记录。 */
    Mono<Void> lockProject(RepairContext context, String project) {
        return initializations.createQuery().where("id", initializationId(context, project)).forUpdate().fetchOne()
            .switchIfEmpty(Mono.error(() -> new IllegalStateException("Missing repair level initialization")))
            .then();
    }

    Mono<Void> prepareNewLevel(RepairConfigurationEntity input, RepairContext context) {
        return levels(context, input.getBusinessProjectId()).collectList().flatMap(existing -> {
            RepairFlowRules.require(existing.stream().noneMatch(row -> Objects.equals(row.getName().trim(), input.getName().trim())),
                "level_name_duplicate");
            if (input.getSortIndex() == null) {
                int maxRank = existing.stream().mapToInt(RepairDefaultLevelService::rank).max().orElse(0);
                RepairFlowRules.require(maxRank < Integer.MAX_VALUE, "level_sort_invalid");
                input.setSortIndex(maxRank + 1);
            }
            var data = new HashMap<>(input.getConfiguration() == null ? Map.<String, Object>of() : input.getConfiguration());
            if (data.get("coefficient") == null) {
                data.put("coefficient", allocateCoefficient(usedCoefficients(existing), input.getSortIndex()));
            }
            input.setConfiguration(data);
            return shiftRanks(context, existing, null, input.getSortIndex());
        });
    }

    Mono<Void> reorder(RepairConfigurationEntity current, int requestedRank, RepairContext context) {
        return levels(context, current.getBusinessProjectId()).collectList()
            .flatMap(existing -> shiftRanks(context, existing, current, requestedRank))
            .then(Mono.defer(() -> Objects.equals(current.getSortIndex(), requestedRank)
                ? Mono.empty() : setRank(current, requestedRank)));
    }

    private Mono<Void> shiftRanks(RepairContext context, List<RepairConfigurationEntity> existing,
                                  RepairConfigurationEntity current, int requestedRank) {
        var shifts = shiftedRanks(existing, current, requestedRank);
        if (shifts.isEmpty()) return Mono.empty();
        var shiftedIds = shifts.keySet().stream().map(row -> {
            if (!Objects.equals(row.getExtension("tenantId"), context.tenantId())) {
                throw new NotFoundException();
            }
            return row.getId();
        }).toList();
        return AssetsHolder.assertPermission(RepairAssetType.repairConfiguration, shiftedIds, CrudAssetPermission.save)
            .thenMany(Flux.fromIterable(shifts.entrySet())
                .concatMap(shift -> setRank(shift.getKey(), shift.getValue()))).then();
    }

    static Map<RepairConfigurationEntity, Integer> shiftedRanks(List<RepairConfigurationEntity> existing,
                                                               RepairConfigurationEntity current, int requestedRank) {
        RepairFlowRules.require(requestedRank > 0, "level_sort_invalid");
        var occupied = new HashMap<Integer, RepairConfigurationEntity>();
        for (var row : existing) {
            if (current == null || !Objects.equals(row.getId(), current.getId())) occupied.put(rank(row), row);
        }
        // 从目标位置向原位置顺移，遇到空位即停止。新增总是向较大的序号顺移。
        int step = current == null || requestedRank < rank(current) ? 1 : -1;
        var shifts = new LinkedHashMap<RepairConfigurationEntity, Integer>();
        for (int rank = requestedRank; occupied.containsKey(rank); rank += step) {
            RepairFlowRules.require(rank < Integer.MAX_VALUE || step < 0, "level_sort_invalid");
            shifts.put(occupied.get(rank), rank + step);
        }
        return shifts;
    }

    private Mono<Void> setRank(RepairConfigurationEntity level, int rank) {
        return configurations.createUpdate()
            .set(RepairConfigurationEntity::getSortIndex, rank)
            .set(RepairConfigurationEntity::getModifyTime, System.currentTimeMillis())
            .where("id", level.getId()).execute()
            .doOnNext(count -> RepairFlowRules.require(count == 1, "configuration_changed")).then();
    }

    private Flux<RepairConfigurationEntity> levels(RepairContext context, String project) {
        return configurations.createQuery().where("applicationId", context.applicationId())
            .and("businessProjectId", project).and("kind", "level")
            .orderBy(SortOrder.asc(RepairConfigurationEntity::getCreateTime),
                SortOrder.asc(RepairConfigurationEntity::getId)).fetch();
    }

    private Mono<Void> seed(RepairContext context, PropertyOrganizationInfo project) {
        return levels(context, project.getId()).collectList().flatMap(existing -> {
            var ranks = initialRanks(existing);
            var used = usedCoefficients(existing);
            var missing = new ArrayList<RepairConfigurationEntity>();
            long now = System.currentTimeMillis();
            for (int i = 0; i < NAMES.size(); i++) {
                int sort = i + 1;
                if (ranks.containsValue(sort)) continue;
                int coefficient = allocateCoefficient(used, sort);
                missing.add(defaultLevel(context, project.getId(), i, coefficient, now));
            }
            return Flux.fromIterable(existing)
                .filter(row -> !Objects.equals(row.getSortIndex(), ranks.get(row.getId())))
                .concatMap(row -> configurations.createUpdate()
                    .set(RepairConfigurationEntity::getSortIndex, ranks.get(row.getId())).where("id", row.getId()).execute())
                .then(Mono.defer(() -> missing.isEmpty() ? Mono.empty()
                    : configurations.insertBatch(Mono.just(missing))
                        .then(Mono.defer(() -> bind(context, project, missing)))));
        });
    }

    static Map<String, Integer> initialRanks(List<RepairConfigurationEntity> existing) {
        var ranks = new HashMap<String, Integer>();
        for (int i = 0; i < NAMES.size(); i++) {
            String name = NAMES.get(i);
            int sort = i + 1;
            existing.stream().filter(row -> name.equals(row.getName().trim())).findFirst()
                .ifPresent(row -> ranks.put(row.getId(), sort));
        }
        int previous = NAMES.size();
        for (var row : existing.stream().sorted(Comparator.comparingInt(RepairDefaultLevelService::rank)).toList()) {
            if (ranks.containsKey(row.getId())) continue;
            previous = Math.max(previous + 1, rank(row));
            ranks.put(row.getId(), previous);
        }
        return ranks;
    }

    static int rank(RepairConfigurationEntity level) {
        return level.getSortIndex() != null && level.getSortIndex() > 0
            ? level.getSortIndex() : Objects.requireNonNullElse(coefficient(level), 1);
    }

    static Integer coefficient(RepairConfigurationEntity level) {
        if (level.getLevelCoefficient() != null) return level.getLevelCoefficient();
        Object value = level.getConfiguration() == null ? null : level.getConfiguration().get("coefficient");
        return value == null ? null : RepairConfigurationRules.levelCoefficient(value);
    }

    private static Set<Integer> usedCoefficients(List<RepairConfigurationEntity> existing) {
        var used = new HashSet<Integer>();
        existing.forEach(level -> used.add(coefficient(level)));
        return used;
    }

    private static int allocateCoefficient(Set<Integer> used, int preferred) {
        if (preferred <= 999 && used.add(preferred)) return preferred;
        return IntStream.rangeClosed(1, 999).filter(used::add).findFirst()
            .orElseThrow(() -> new BusinessException("error.repair.level_coefficient_duplicate", 400));
    }

    private RepairConfigurationEntity defaultLevel(RepairContext context, String project, int index, int coefficient, long now) {
        var row = new RepairConfigurationEntity();
        row.setId(IDGenerator.MD5.generate());
        row.setApplicationId(context.applicationId());
        row.setBusinessProjectId(project);
        row.setExtension("tenantId", context.tenantId());
        row.setKind("level");
        row.setName(NAMES.get(index));
        row.setSortIndex(index + 1);
        row.setEnabled(true);
        row.setCreatorId(context.userId());
        row.setCreatorName(context.userName());
        row.setCreateTime(now);
        row.setModifyTime(now);
        row.setConfiguration(Map.of("color", COLORS.get(index), "coefficient", coefficient));
        RepairConfigurationRules.validate(row);
        return row;
    }

    private Mono<Void> bind(RepairContext context, PropertyOrganizationInfo project, List<RepairConfigurationEntity> rows) {
        var ids = rows.stream().map(RepairConfigurationEntity::getId).toList();
        String assetType = RepairAssetType.repairConfiguration.getId();
        var targets = Flux.just(
            new AssetBindRequest("business_application", context.applicationId(), assetType, ids, List.of(), true, null),
            new AssetBindRequest("org", project.getOrganizationId(), assetType, ids, List.of(), true, null));
        if (!PropertyPartition.local(context.tenantId())) {
            targets = targets.startWith(new AssetBindRequest("tenant", context.tenantId(), assetType, ids, List.of(), true, null));
        }
        return bindings.bindAssets(targets);
    }

    private static String initializationId(RepairContext context, String project) {
        return UUID.nameUUIDFromBytes((context.tenantId() + "\n" + context.applicationId() + "\n" + project)
            .getBytes(StandardCharsets.UTF_8)).toString();
    }
}
