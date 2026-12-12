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
import org.springframework.stereotype.Service;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.*;

/** 项目由已关联组织的空间根节点标识。 */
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

    public Mono<List<ProjectOption>> projects() {
        return projects(null, false);
    }

    /** 组织范围用于定位，组织和空间根节点分别按资产读取权限过滤。 */
    public Mono<List<ProjectOption>> projects(String organizationId, boolean includeDescendants) {
        var query = organizations.createQuery().where("deleted", false);
        if (organizationId != null && !includeDescendants) {
            query.and("id", organizationId);
        }
        var candidates = query.fetch();
        if (organizationId != null && includeDescendants) {
            candidates = candidates.collectList()
                    .flatMapMany(nodes -> Flux.fromIterable(organizationSubtree(nodes, organizationId)));
        }
        return authenticated()
                .thenMany(AssetsHolder.filterAssets(
                        candidates,
                        ArchiveScope.ORGANIZATION,
                        PropertyOrganizationEntity::getId,
                        CrudAssetPermission.read))
                .collectMap(PropertyOrganizationEntity::getId)
                .flatMap(allowed -> {
                    if (allowed.isEmpty() || organizationId != null && !allowed.containsKey(organizationId)) {
                        return Mono.just(List.<ProjectOption>of());
                    }
                    return bindings.createQuery()
                            .in("organizationId", allowed.keySet())
                            .and("deleted", false)
                            .fetch()
                            .collectMap(PropertySpaceBindingEntity::getId)
                            .flatMap(linked -> {
                                if (linked.isEmpty()) return Mono.just(List.<ProjectOption>of());
                                return AssetsHolder.filterAssets(
                                                spaces.createQuery().in("id", linked.keySet())
                                                        .isNull("parentId").and("deleted", false).fetch(),
                                                ArchiveScope.SPACE,
                                                PropertySpaceEntity::getId,
                                                CrudAssetPermission.read)
                                        .map(root -> {
                                            var organization = allowed.get(linked.get(root.getId()).getOrganizationId());
                                            return new ProjectOption(root.getId(), root.getName(),
                                                    organization.getId(), organization.getName());
                                        })
                                        .sort(Comparator.comparing(ProjectOption::organizationName)
                                                .thenComparing(ProjectOption::name)
                                                .thenComparing(ProjectOption::id))
                                        .collectList();
                            });
                });
    }

    // 按原始父子关系遍历，避免漏掉隔着不可见父节点、但本身有读取权限的下级组织。
    private static List<PropertyOrganizationEntity> organizationSubtree(
            List<PropertyOrganizationEntity> nodes, String rootId) {
        var children = new HashMap<String, List<PropertyOrganizationEntity>>();
        PropertyOrganizationEntity root = null;
        for (var node : nodes) {
            if (rootId.equals(node.getId())) root = node;
            if (node.getParentId() != null) {
                children.computeIfAbsent(node.getParentId(), ignored -> new ArrayList<>()).add(node);
            }
        }
        if (root == null) return List.of();

        var queue = new ArrayDeque<PropertyOrganizationEntity>();
        var visited = new HashSet<String>();
        var subtree = new ArrayList<PropertyOrganizationEntity>();
        queue.add(root);
        while (!queue.isEmpty()) {
            var node = queue.remove();
            if (visited.add(node.getId())) {
                subtree.add(node);
                queue.addAll(children.getOrDefault(node.getId(), List.of()));
            }
        }
        return subtree;
    }

    public record ProjectOption(String id, String name, String organizationId, String organizationName) {}

    public record Project(PropertySpaceEntity root, PropertyOrganizationEntity organization) {}

    public Mono<Project> project(String projectId) {
        return project(projectId, false);
    }

    private Mono<Project> project(String projectId, boolean forUpdate) {
        if (projectId == null || projectId.isBlank()) return Mono.error(error("project_required", 400));
        var query = new QueryParamEntity();
        query.setForUpdate(forUpdate);
        return authenticated()
                .then(spaces.createQuery().setParam(query).where("id", projectId)
                        .and("deleted", false).isNull("parentId").fetchOne())
                .flatMap(root -> bindings.findById(projectId)
                        .filter(binding -> !Boolean.TRUE.equals(binding.getDeleted()))
                        .mapNotNull(PropertySpaceBindingEntity::getOrganizationId)
                        .filter(id -> !id.isBlank())
                        .flatMap(organizationId -> AssetsHolder.assertPermission(
                                        ORGANIZATION, organizationId, CrudAssetPermission.read)
                                .then(AssetsHolder.assertPermission(SPACE, projectId, CrudAssetPermission.read))
                                .then(organizations.findById(organizationId))
                                .filter(row -> !Boolean.TRUE.equals(row.getDeleted()))
                                .map(organization -> new Project(root, organization))))
                .switchIfEmpty(Mono.error(error("project_not_found", 404)));
    }

    public Mono<List<String>> projectOrganizationIds(String projectId) {
        return projectOrganizations(projectId)
                .map(rows -> rows.stream().map(PropertyOrganizationEntity::getId).toList());
    }

    public Mono<List<PropertyOrganizationEntity>> projectOrganizations(String projectId) {
        return project(projectId).flatMap(resolved -> organizations.createQuery()
                .where("deleted", false)
                .fetch()
                .collectList()
                .flatMap(rows -> AssetsHolder.filterAssets(
                        Flux.fromIterable(organizationSubtree(rows, resolved.organization().getId())),
                        ORGANIZATION, PropertyOrganizationEntity::getId, CrudAssetPermission.read)
                        .collectList()));
    }

    public Mono<String> archiveName(String projectId, CrudAssetPermission permission) {
        return project(projectId).flatMap(project -> spaces(project, null, permission)
                .filter(nodes -> !nodes.isEmpty())
                .switchIfEmpty(Mono.error(new AccessDenyException.NoStackTrace()))
                .thenReturn(project.root().getName()));
    }

    public Mono<Void> lock(String projectId) {
        return project(projectId, true).then();
    }

    public Mono<Void> lockOrganization(String organizationId) {
        var query = new QueryParamEntity();
        query.setForUpdate(true);
        return organizations.createQuery().setParam(query)
                .where("id", organizationId).and("deleted", false)
                .fetchOne().switchIfEmpty(Mono.error(error("project_not_found", 404))).then();
    }

    public Mono<List<PropertySpaceEntity>> spaces(
            String projectId, String spaceId, CrudAssetPermission permission) {
        return project(projectId).flatMap(project -> spaces(project, spaceId, permission));
    }

    public Mono<List<PropertySpaceEntity>> spaces(
            Project project, String spaceId, CrudAssetPermission permission) {
        return spaces.createQuery().where("rootId", project.root().getId())
                .and("deleted", false).fetch()
                .take(20001)
                .collectList()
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
