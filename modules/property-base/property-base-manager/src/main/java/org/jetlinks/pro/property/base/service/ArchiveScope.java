package org.jetlinks.pro.property.base.service;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import lombok.RequiredArgsConstructor;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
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
    private final PropertyOrganizationService organizations;
    private final SaasProjectSource source;
    public static final String COMMUNITY = "space-residential-community";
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
        return PropertyPartition.authenticated();
    }

    public Mono<List<ProjectOption>> projects() {
        return projects(null, false);
    }

    /** 参数只缩小本人在职组织范围。多个组织关联同一小区时按组织 ID 稳定选取展示项。 */
    public Mono<List<ProjectOption>> projects(String organizationId, boolean includeDescendants) {
        return resolve(organizationId, includeDescendants)
                .distinct(project -> project.root().getId())
                .map(project -> new ProjectOption(project.root().getId(), project.root().getName(),
                        project.organization().getId(), project.organization().getName()))
                .sort(Comparator.comparing(ProjectOption::organizationName)
                        .thenComparing(ProjectOption::name).thenComparing(ProjectOption::id))
                .collectList();
    }

    private Flux<Project> resolve(String filter, boolean descendants) {
        return authenticated().flatMap(source::memberships)
                .filter(ids -> !ids.isEmpty())
                .flatMapMany(ids -> organizations.platformRows().flatMapMany(rows -> {
                    var candidates = filter == null ? rows : descendants
                            ? organizationSubtree(rows, filter)
                            : rows.stream().filter(row -> filter.equals(row.getId())).toList();
                    return organizations.readable(candidates)
                            .collectMap(PlatformOrganization::getId)
                            .filter(allowed -> filter == null || allowed.containsKey(filter))
                            .flatMapMany(allowed -> {
                                allowed.keySet().retainAll(ids);
                                if (allowed.isEmpty()) return Flux.empty();
                                return linkedProjects(allowed);
                            });
                }));
    }

    private Flux<Project> linkedProjects(Map<String, PlatformOrganization> allowed) {
        var query = spaces.createQuery().where("deleted", false)
                .isNull("parentId").and("spaceKind", COMMUNITY);
        return AssetsHolder.filterAssets(query.fetch(), SPACE, PropertySpaceEntity::getId, CrudAssetPermission.read)
                .buffer(256)
                .concatMap(batch -> {
                    var roots = new HashMap<String, PropertySpaceEntity>();
                    batch.forEach(root -> roots.put(root.getId(), root));
                    return source.links(roots.keySet())
                            .filter(link -> roots.containsKey(link.spaceId()) && allowed.containsKey(link.organizationId()))
                            .sort(Comparator.comparing(SaasProjectSource.Link::organizationId))
                            .map(link -> new Project(roots.get(link.spaceId()), allowed.get(link.organizationId())));
                });
    }

    private Flux<Project> authorized(String projectId) {
        return authenticated().then(spaces.findById(projectId))
                .filter(root -> !Boolean.TRUE.equals(root.getDeleted()) && root.getParentId() == null
                        && COMMUNITY.equals(root.getSpaceKind()))
                .switchIfEmpty(Mono.error(error("project_not_found", 404)))
                .flatMapMany(root -> source.links(List.of(projectId))
                        .filter(link -> projectId.equals(link.spaceId()))
                        .map(SaasProjectSource.Link::organizationId).distinct().collectList()
                        .flatMapMany(ids -> organizations.platformRows().flatMapMany(rows -> {
                            var bound = rows.stream().filter(row -> ids.contains(row.getId())).toList();
                            if (bound.isEmpty()) return Flux.error(error("project_not_found", 404));
                            return AssetsHolder.assertPermission(SPACE, projectId, CrudAssetPermission.read)
                                    .then(authenticated().flatMap(source::memberships))
                                    .flatMapMany(member -> organizations.readable(bound)
                                            .filter(row -> member.contains(row.getId())))
                                    .sort(Comparator.comparing(PlatformOrganization::getId))
                                    .map(row -> new Project(root, row))
                                    .switchIfEmpty(Flux.error(new AccessDenyException.NoStackTrace()));
                        })));
    }

    // 按原始父子关系遍历，避免漏掉隔着不可见父节点、但本身有读取权限的下级组织。
    private static List<PlatformOrganization> organizationSubtree(
            List<PlatformOrganization> nodes, String rootId) {
        var children = new HashMap<String, List<PlatformOrganization>>();
        PlatformOrganization root = null;
        for (var node : nodes) {
            if (rootId.equals(node.getId())) root = node;
            if (node.getParentId() != null) {
                children.computeIfAbsent(node.getParentId(), ignored -> new ArrayList<>()).add(node);
            }
        }
        if (root == null) return List.of();

        var queue = new ArrayDeque<PlatformOrganization>();
        var visited = new HashSet<String>();
        var subtree = new ArrayList<PlatformOrganization>();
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

    public record Project(PropertySpaceEntity root, PlatformOrganization organization) {}

    public Mono<Project> project(String projectId) {
        return project(projectId, false);
    }

    private Mono<Project> project(String projectId, boolean forUpdate) {
        if (projectId == null || projectId.isBlank()) return Mono.error(error("project_required", 400));
        return authorized(projectId).next()
                .flatMap(project -> {
                    if (!forUpdate) return Mono.just(project);
                    var query = new QueryParamEntity();
                    query.setForUpdate(true);
                    return spaces.createQuery().setParam(query).where("id", projectId)
                            .and("deleted", false).isNull("parentId").and("spaceKind", COMMUNITY)
                            .fetchOne().map(root -> new Project(root, project.organization()))
                            .switchIfEmpty(Mono.error(error("project_not_found", 404)));
                });
    }

    /** 先校验可访问的小区，再取其直接绑定且可读的组织，不扩展子部门。 */
    public Mono<Set<String>> employeeOrganizations(String projectId) {
        Mono<List<String>> roots = projectId == null
                ? projects().map(rows -> rows.stream().map(ProjectOption::id).toList())
                : project(projectId).map(row -> List.of(row.root().getId()));
        return roots.filter(ids -> !ids.isEmpty())
                .flatMap(ids -> source.links(ids).filter(link -> ids.contains(link.spaceId()))
                        .map(SaasProjectSource.Link::organizationId).collect(java.util.stream.Collectors.toSet()))
                .filter(ids -> !ids.isEmpty())
                .flatMap(ids -> organizations.platformRows().flatMapMany(rows -> organizations.readable(
                                rows.stream().filter(org -> ids.contains(org.getId())).toList()))
                        .map(PlatformOrganization::getId).collect(java.util.stream.Collectors.toSet()))
                .defaultIfEmpty(Set.of());
    }

    public Mono<List<String>> projectOrganizationIds(String projectId) {
        return projectOrganizations(projectId)
                .map(rows -> rows.stream().map(PlatformOrganization::getId).toList());
    }

    public Mono<List<PlatformOrganization>> projectOrganizations(String projectId) {
        if (projectId == null || projectId.isBlank()) return Mono.error(error("project_required", 400));
        return authorized(projectId).map(Project::organization).collectList()
                .flatMap(bound -> organizations.platformRows()
                        .flatMapMany(rows -> organizations.readable(bound.stream()
                                .flatMap(org -> organizationSubtree(rows, org.getId()).stream()).toList()))
                        .distinct(PlatformOrganization::getId).collectList());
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

    public Mono<List<PropertySpaceEntity>> spaces(
            String projectId, String spaceId, CrudAssetPermission permission) {
        return project(projectId).flatMap(project -> spaces(project, spaceId, permission));
    }

    public Mono<List<PropertySpaceEntity>> spaces(
            Project project, String spaceId, CrudAssetPermission permission) {
        return nodes(project, spaceId, permission, permission == CrudAssetPermission.read);
    }

    /** 客户身份及住户关系按原节点授权读取，避免空间导航权限扩大个人资料范围。 */
    public Mono<List<PropertySpaceEntity>> customerSpaces(
            String projectId, String spaceId, CrudAssetPermission permission) {
        return project(projectId).flatMap(project -> nodes(project, spaceId, permission, false));
    }

    private Mono<List<PropertySpaceEntity>> nodes(
            Project project, String spaceId, CrudAssetPermission permission, boolean inheritRead) {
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
                            var nodes = Flux.fromIterable(all)
                                    .filter(node -> selected.isEmpty() || selected.contains(node.getId()));
                            // 小区已按人员、组织和根空间授权。下级空间继承读取权限，写操作仍逐节点校验。
                            if (inheritRead) return nodes.collectList();
                            Mono<Void> check = selected.isEmpty()
                                    ? Mono.empty()
                                    : AssetsHolder.assertPermission(SPACE, spaceId, permission);
                            return check.thenMany(AssetsHolder.filterAssets(
                                            nodes, SPACE, PropertySpaceEntity::getId, permission))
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
