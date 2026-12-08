package org.jetlinks.pro.property.base.service;

import lombok.RequiredArgsConstructor;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.exception.UnAuthorizedException;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.entity.*;
import org.jetlinks.pro.property.base.organization.OrganizationType;
import org.springframework.stereotype.Service;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.*;
import java.util.function.Function;

/** 档案按 SaaS 空间资产授权；旧项目入口继续校验组织及绑定。 */
@Service
@RequiredArgsConstructor
public class ArchiveScope {
    public static final AssetType SPACE = AssetType.of("space");
    public static final AssetType ORGANIZATION = AssetType.of("organization");
    private final ReactiveRepository<PropertyOrganizationEntity, String> organizations;
    private final ReactiveRepository<PropertySpaceBindingEntity, String> bindings;
    private final ReactiveRepository<PropertySpaceEntity, String> spaces;

    /** 沿完整镜像的父链派生展示字段；权限裁剪后仅返回允许访问的空间记录。 */
    static void attachSpaceInformation(List<PropertySpaceEntity> nodes) {
        var index = new HashMap<String, PropertySpaceEntity>();
        nodes.forEach(node -> index.put(node.getId(), node));
        for (var node : nodes) {
            var segments = new LinkedList<PropertySpaceEntity.SpaceSegment>();
            var seen = new HashSet<String>();
            var current = node;
            while (current != null && seen.add(current.getId())) {
                segments.addFirst(
                        new PropertySpaceEntity.SpaceSegment(
                                current.getId(),
                                current.getName(),
                                current.getSpaceTypeId(),
                                current.getSpaceTypeName()));
                current = current.getParentId() == null ? null : index.get(current.getParentId());
            }
            node.setSpaceSegments(List.copyOf(segments));
        }
    }

    public Mono<Authentication> authenticated() {
        return Authentication.currentReactive()
                .switchIfEmpty(Mono.error(UnAuthorizedException.NoStackTrace::new));
    }

    public Mono<PropertyOrganizationEntity> project(String id, CrudAssetPermission permission) {
        if (id == null || id.isBlank()) return Mono.error(error("project_required", 400));
        return authenticated()
                .then(AssetsHolder.assertPermission(ORGANIZATION, id, permission))
                .then(organizations.findById(id))
                .filter(
                        o ->
                                !Boolean.TRUE.equals(o.getDeleted())
                                        && o.getOrganizationType() == OrganizationType.project)
                .switchIfEmpty(Mono.error(error("project_not_found", 404)));
    }

    private record RootArchive(PropertySpaceEntity root, Optional<String> legacyProject) {}

    /** 旧绑定只用于定位存量档案及复用事务锁；授权始终基于所选根下的空间资产。 */
    public <T> Mono<T> inRoot(String rootId, Function<String, Mono<T>> action) {
        if (rootId == null || rootId.isBlank()) return Mono.error(error("space_not_found", 404));
        return authenticated()
                .then(spaces.findById(rootId))
                .filter(root -> root.getParentId() == null && !Boolean.TRUE.equals(root.getDeleted()))
                .switchIfEmpty(Mono.error(error("space_not_found", 404)))
                .flatMap(root -> legacyProject(rootId)
                        .flatMap(legacy -> action.apply(legacy.orElse(rootId))
                                .contextWrite(context -> context.put(
                                        RootArchive.class, new RootArchive(root, legacy)))));
    }

    private Mono<Optional<String>> legacyProject(String rootId) {
        return bindings.findById(rootId)
                .filter(binding -> !Boolean.TRUE.equals(binding.getDeleted()))
                .mapNotNull(PropertySpaceBindingEntity::getOrganizationId)
                .filter(id -> !id.isBlank())
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty());
    }

    /** HTTP 档案入口二选一，已有项目调用维持原授权路径。 */
    public <T> Mono<T> forArchive(String projectId, String rootId, Function<String, Mono<T>> action) {
        if (rootId == null) return action.apply(projectId);
        if (projectId != null) return Mono.error(error("invalid_field", 400));
        return inRoot(rootId, action);
    }

    public Mono<String> archiveName(String projectId, CrudAssetPermission permission) {
        return Mono.deferContextual(context -> {
            if (!context.hasKey(RootArchive.class)) {
                return project(projectId, permission).map(PropertyOrganizationEntity::getName);
            }
            RootArchive archive = context.get(RootArchive.class);
            return spaces(projectId, null, permission)
                    .filter(nodes -> !nodes.isEmpty())
                    .switchIfEmpty(Mono.error(new AccessDenyException.NoStackTrace()))
                    .thenReturn(archive.root().getName());
        });
    }

    /** 依次锁定旧项目和空间根，与旧绑定变更保持相同锁顺序。 */
    public Mono<Void> lock(String projectId) {
        return Mono.deferContextual(context -> {
            RootArchive archive = context.getOrDefault(RootArchive.class, null);
            if (archive == null) return lockProject(projectId);

            var rootId = archive.root().getId();
            Mono<Void> lock = archive.legacyProject().map(this::lockProject).orElseGet(Mono::empty);
            var query = new QueryParamEntity();
            query.setForUpdate(true);
            return lock.then(Mono.defer(() -> spaces.createQuery().setParam(query)
                            .where("id", rootId).and("deleted", false).isNull("parentId")
                            .fetchOne().switchIfEmpty(Mono.error(error("space_not_found", 404)))))
                    .then(Mono.defer(() -> legacyProject(rootId)))
                    .filter(archive.legacyProject()::equals)
                    .switchIfEmpty(Mono.error(error("version_conflict", 409)))
                    .then();
        });
    }

    private Mono<Void> lockProject(String projectId) {
        var query = new QueryParamEntity();
        query.setForUpdate(true);
        return organizations.createQuery().setParam(query)
                .where("id", projectId).and("deleted", false)
                .fetchOne().switchIfEmpty(Mono.error(error("project_not_found", 404))).then();
    }

    public Mono<List<PropertySpaceEntity>> spaces(
            String projectId, String spaceId, CrudAssetPermission permission) {
        Mono<List<String>> rootsForQuery = Mono.deferContextual(context -> {
            RootArchive archive = context.getOrDefault(RootArchive.class, null);
            if (archive != null) return Mono.just(List.of(archive.root().getId()));
            return project(projectId, permission)
                .thenMany(
                        bindings.createQuery()
                                .where("organizationId", projectId)
                                .and("deleted", false)
                                .fetch())
                .map(PropertySpaceBindingEntity::getId)
                .collectList();
        });
        return rootsForQuery.flatMap(
                        roots ->
                                roots.isEmpty()
                                        ? Mono.just(List.<PropertySpaceEntity>of())
                                        : spaces.createQuery()
                                                .in("rootId", roots)
                                                .and("deleted", false)
                                                .fetch()
                                                .take(20001)
                                                .collectList())
                .flatMap(
                        all -> {
                            if (all.size() > 20000) return Mono.error(error("too_many", 400));
                            attachSpaceInformation(all);
                            Set<String> selected = new HashSet<>();
                            if (spaceId != null && !spaceId.isBlank()) {
                                if (all.stream().noneMatch(e -> e.getId().equals(spaceId)))
                                    return Mono.error(error("space_not_found", 404));
                                selected.add(spaceId);
                                boolean changed;
                                do {
                                    changed = false;
                                    for (var node : all)
                                        if (selected.contains(node.getParentId()))
                                            changed |= selected.add(node.getId());
                                } while (changed);
                            }
                            Mono<Void> check =
                                    spaceId == null || spaceId.isBlank()
                                            ? Mono.empty()
                                            : AssetsHolder.assertPermission(
                                                    SPACE, spaceId, permission);
                            return check.thenMany(
                                            AssetsHolder.filterAssets(
                                                    Flux.fromIterable(all)
                                                            .filter(
                                                                    e ->
                                                                            selected.isEmpty()
                                                                                    || selected
                                                                                            .contains(
                                                                                                    e
                                                                                                            .getId())),
                                                    SPACE,
                                                    PropertySpaceEntity::getId,
                                                    permission))
                                    .collectList();
                        });
    }

    public Mono<PropertySpaceEntity> space(
            String projectId, String spaceId, CrudAssetPermission permission) {
        return spaces(projectId, spaceId, permission)
                .flatMapMany(Flux::fromIterable)
                .filter(e -> e.getId().equals(spaceId))
                .next()
                .switchIfEmpty(Mono.error(error("space_not_found", 404)));
    }

    public static BusinessException error(String suffix, int status) {
        return new BusinessException.NoStackTrace("error.property_archive_" + suffix, status);
    }
}
