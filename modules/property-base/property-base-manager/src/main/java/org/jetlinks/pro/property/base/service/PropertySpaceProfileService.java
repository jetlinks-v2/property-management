package org.jetlinks.pro.property.base.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.entity.PropertyDictionaryTypeEntity;
import org.jetlinks.pro.property.base.entity.PropertySpaceEntity;
import org.jetlinks.pro.property.base.entity.PropertySpaceProfileEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.jetlinks.pro.property.base.service.ArchiveScope.error;

/** 空间分类独立于房屋资料。只为可见节点返回分类和识别所需的镜像信息。 */
@Service
@RequiredArgsConstructor
public class PropertySpaceProfileService {
    static final String DICTIONARY = "property-space-type";
    // 未初始化新字典的存量项目也可使用标准分类。已配置的停用、删除状态始终优先。
    private static final List<Option> DEFAULTS = List.of(
            "community", "zone", "building", "unit", "floor", "room",
            "garage", "garageFloor", "parkingSpace", "publicArea", "other")
            .stream().map(value -> new Option(value, null, true)).toList();
    private static final int MAX_BATCH = 500;
    private final ReactiveRepository<PropertySpaceProfileEntity, String> profiles;
    private final ReactiveRepository<PropertyDictionaryTypeEntity, String> types;
    private final PropertyDictionaryService dictionaries;
    private final ArchiveScope scope;

    public record Option(String value, String text, boolean enabled) {}
    public record Profile(String spaceId, String sourceCode, Long sourceUpdateTime, String spaceType,
                          Integer floorNumber, long version, boolean writable) {}
    public record Directory(List<Option> options, List<Profile> nodes) {}

    /** 空字符串显式清除分类。提交时同时校验本地版本与预览时的来源时间。 */
    public record Change(String spaceId, String spaceType, Integer floorNumber,
                         Long version, Long sourceUpdateTime) {}

    public Mono<Directory> list(String projectId) {
        return scope.spaces(projectId, null, CrudAssetPermission.read)
                .flatMap(nodes -> Mono.zip(writable(nodes), existing(nodes), options(false))
                        .map(result -> new Directory(result.getT3(), nodes.stream()
                                .map(node -> view(node, result.getT2().get(node.getId()), result.getT1()))
                                .toList())));
    }

    private Profile view(PropertySpaceEntity node, PropertySpaceProfileEntity profile, Set<String> allowed) {
        boolean root = node.getParentId() == null;
        boolean sameProject = !root && profile != null && node.getRootId().equals(profile.getProjectId());
        boolean classified = sameProject && !profile.getDeleted();
        return new Profile(node.getId(), node.getSourceCode(), node.getSourceUpdateTime(),
                root ? "community" : classified ? profile.getSpaceType() : null,
                classified ? profile.getFloorNumber() : null,
                sameProject ? profile.getVersion() : 0L, !root && allowed.contains(node.getId()));
    }

    private Mono<List<Option>> options(boolean lock) {
        // 写入时与字典维护共用分类行锁，在取得锁之后读取启停状态。
        var query = new QueryParamEntity();
        query.setForUpdate(lock);
        return types.createQuery().setParam(query)
                .where("id", PropertyDictionaryService.identity("type", DICTIONARY)).fetchOne()
                .flatMap(type -> {
                    if (type.getDeleted()) return Mono.just(List.<Option>of());
                    return dictionaries.items(DICTIONARY).map(items -> items.stream()
                            .map(item -> new Option(item.getValue(), item.getText(),
                                    type.getEnabled() && item.getEnabled()))
                            .toList());
                })
                .defaultIfEmpty(DEFAULTS);
    }

    private Mono<Set<String>> writable(List<PropertySpaceEntity> nodes) {
        return AssetsHolder.filterAssets(Flux.fromIterable(nodes), ArchiveScope.SPACE,
                        PropertySpaceEntity::getId, CrudAssetPermission.save)
                .map(PropertySpaceEntity::getId).collect(Collectors.toSet());
    }

    private Mono<Map<String, PropertySpaceProfileEntity>> existing(List<PropertySpaceEntity> nodes) {
        if (nodes.isEmpty()) return Mono.just(Map.of());
        return profiles.createQuery().in("id", nodes.stream().map(PropertySpaceEntity::getId).toList())
                .fetch().collectMap(PropertySpaceProfileEntity::getId);
    }

    /** 与同步和组织绑定共用项目根锁，整批校验后再写入，单次最多 500 个以限制锁占用。 */
    @Transactional
    public Mono<Void> save(String projectId, List<Change> changes) {
        return Mono.defer(() -> {
            if (changes == null || changes.isEmpty() || changes.size() > MAX_BATCH)
                return Mono.error(error("profile_batch", 400));
            var byId = new LinkedHashMap<String, Change>();
            for (var change : changes) {
                if (change == null || change.spaceId() == null || change.spaceType() == null
                        || change.spaceId().equals(projectId) || byId.put(change.spaceId(), change) != null)
                    return Mono.error(error("profile_invalid", 400));
                PropertyDictionaryService.version(change.version());
            }
            return scope.lock(projectId)
                    .then(scope.spaces(projectId, null, CrudAssetPermission.read))
                    .map(nodes -> nodes.stream().filter(node -> byId.containsKey(node.getId())).toList())
                    .filter(nodes -> nodes.size() == byId.size())
                    .switchIfEmpty(Mono.error(AccessDenyException.NoStackTrace::new))
                    .flatMap(nodes -> AssetsHolder.assertPermission(
                                    ArchiveScope.SPACE, byId.keySet(), CrudAssetPermission.save)
                            .then(Mono.defer(() -> prepare(projectId, nodes, byId))));
        });
    }

    private Mono<Void> prepare(String projectId, List<PropertySpaceEntity> nodes, Map<String, Change> changes) {
        return options(true)
                .map(rows -> rows.stream().filter(Option::enabled).map(Option::value).collect(Collectors.toSet()))
                .flatMap(enabled -> existing(nodes).flatMap(saved -> {
                    for (var node : nodes) {
                        validate(changes.get(node.getId()), node, saved.get(node.getId()), enabled);
                    }
                    return scope.authenticated().flatMap(auth -> persist(projectId, changes.values(), saved, auth));
                }));
    }

    private Mono<Void> persist(String projectId, Collection<Change> changes,
                               Map<String, PropertySpaceProfileEntity> saved, Authentication auth) {
        var inserts = new ArrayList<PropertySpaceProfileEntity>();
        var updates = new LinkedHashMap<Update, List<String>>();
        for (var change : changes) {
            var old = saved.get(change.spaceId());
            if (old == null) {
                var profile = new PropertySpaceProfileEntity();
                PropertyDictionaryService.init(profile, auth);
                profile.setId(change.spaceId());
                profile.setProjectId(projectId);
                profile.setSpaceType(change.spaceType());
                profile.setFloorNumber(change.floorNumber());
                profile.setVersion(1L);
                inserts.add(profile);
            } else {
                var key = new Update(change.spaceType(), change.floorNumber(), old.getVersion());
                updates.computeIfAbsent(key, ignored -> new ArrayList<>()).add(change.spaceId());
            }
        }
        Mono<Void> create = inserts.isEmpty() ? Mono.empty() : profiles.insertBatch(inserts).then();
        return create.thenMany(Flux.fromIterable(updates.entrySet())
                .concatMap(group -> update(projectId, auth, group.getKey(), group.getValue()))).then();
    }

    private static void validate(Change change, PropertySpaceEntity node,
                                 PropertySpaceProfileEntity old, Set<String> enabled) {
        boolean sameProject = old != null && node.getRootId().equals(old.getProjectId());
        if (!Objects.equals(change.sourceUpdateTime(), node.getSourceUpdateTime())
                || change.version() != (sameProject ? old.getVersion().longValue() : 0L))
            throw error("version_conflict", 409);
        String type = change.spaceType();
        if (type.isEmpty()) {
            if (!sameProject || old.getDeleted() || change.floorNumber() != null)
                throw error("profile_invalid", 400);
            return;
        }
        if ("community".equals(type) || !enabled.contains(type))
            throw error("dictionary_value_unavailable", 409);
        Integer number = change.floorNumber();
        boolean floor = "floor".equals(type) || "garageFloor".equals(type);
        if (floor != (number != null) || (number != null && (number == 0 || number < -999 || number > 999)))
            throw error("profile_floor", 400);
    }

    private record Update(String type, Integer floor, long version) {}

    /** 同分类、层号、版本合并更新。清除保留审计及版本，避免旧预览复写。 */
    private Mono<Void> update(String projectId, Authentication auth, Update group, List<String> ids) {
        var update = PropertyDictionaryService.audit(profiles.createUpdate(), auth, group.version());
        if (group.type().isEmpty()) {
            update.set("deleted", true).set("deletedTime", System.currentTimeMillis());
        } else {
            update.set("projectId", projectId).set("spaceType", group.type())
                    .set("deleted", false).setNull("deletedTime");
            if (group.floor() == null) update.setNull("floorNumber");
            else update.set("floorNumber", group.floor());
        }
        return update.where("version", group.version()).in("id", ids).execute()
                .filter(count -> count == ids.size())
                .switchIfEmpty(Mono.error(error("version_conflict", 409))).then();
    }
}
