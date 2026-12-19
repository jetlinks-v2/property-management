package org.jetlinks.pro.property.base.service;

import static org.jetlinks.pro.property.base.service.ArchiveScope.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.entity.*;
import org.springframework.stereotype.Service;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.*;
import java.util.function.Predicate;

/** 组织和空间关联由平台维护，物业仅读取授权档案。 */
@Service
@RequiredArgsConstructor
public class PropertySpaceService {
    private final ArchiveScope scope;
    private final ReactiveRepository<PropertySpaceEntity, String> spaces;
    private final PropertyCustomerService customers;

    public Mono<List<SpaceView>> roots() {
        return scope.projects().flatMapMany(Flux::fromIterable)
                .map(project -> {
                    var view = new SpaceView();
                    view.setId(project.id());
                    view.setRootId(project.id());
                    view.setName(project.name());
                    view.setOrganizationId(project.organizationId());
                    return view;
                }).collectList();
    }

    /** 档案导航只加载当前人员获授权的小区及其下级空间。 */
    public Mono<List<SpaceView>> archiveTree() {
        return scope.projects().flatMapMany(Flux::fromIterable)
                .map(ArchiveScope.ProjectOption::id)
                .buffer(256)
                .concatMap(ids -> spaces.createQuery().in("rootId", ids).and("deleted", false).fetch())
                .take(20001)
                .collectList()
                .map(nodes -> previewTree(nodes));
    }

    public Mono<List<SpaceView>> tree(String projectId) {
        return scope.spaces(projectId, null, CrudAssetPermission.read)
                .map(nodes -> previewTree(nodes));
    }

    /** 收费空间仅保留有效客户所在节点及授权祖先，来源 leaf 不承担业务可选资格。 */
    public Mono<List<SpaceView>> customerTree(String projectId) {
        return Mono.zip(tree(projectId), customers.boundSpaceIds(projectId))
                .map(values -> retainBranches(values.getT1(), node -> {
                    node.setCustomerBound(values.getT2().contains(node.getId()));
                    return node.getCustomerBound();
                }));
    }

    /** 客户管理保留待绑定的房间及其上级，按需限制为已绑定房间。 */
    public Mono<List<SpaceView>> roomTree(String projectId, boolean customerBound) {
        return (customerBound ? customerTree(projectId) : tree(projectId))
                .map(nodes -> retainBranches(nodes, node -> "space-room".equals(node.getSpaceKind())
                        && (!customerBound || Boolean.TRUE.equals(node.getCustomerBound()))));
    }

    private static List<SpaceView> retainBranches(List<SpaceView> nodes, Predicate<SpaceView> matches) {
        var result = new ArrayList<SpaceView>();
        for (var node : nodes) {
            node.setChildren(retainBranches(node.getChildren(), matches));
            if (matches.test(node) || !node.getChildren().isEmpty()) result.add(node);
        }
        return result;
    }

    public Mono<List<SpaceView>> rootTree(String rootId) {
        return scope.authenticated().then(spaces.findById(rootId))
                .filter(root -> root.getParentId() == null && !Boolean.TRUE.equals(root.getDeleted()))
                .switchIfEmpty(Mono.error(error("space_not_root", 409)))
                .then(tree(rootId));
    }

    private static List<SpaceView> previewTree(
            List<PropertySpaceEntity> nodes) {
        if (nodes.size() > 20000) throw error("too_many", 400);
        var order =
                Comparator.comparing(
                                PropertySpaceEntity::getSortIndex,
                                Comparator.nullsLast(Long::compareTo))
                        .thenComparing(PropertySpaceEntity::getId);
        var byId = new LinkedHashMap<String, SpaceView>();
        nodes.stream().sorted(order).forEach(node -> byId.put(node.getId(), view(node)));
        var result = new ArrayList<SpaceView>();
        byId.values()
                .forEach(
                        node -> {
                            var parent = byId.get(node.getParentId());
                            if (parent == null) result.add(node);
                            else parent.getChildren().add(node);
                        });
        return result;
    }

    private static SpaceView view(PropertySpaceEntity node) {
        var result = new SpaceView();
        result.setId(node.getId());
        result.setName(node.getName());
        result.setParentId(node.getParentId());
        result.setRootId(node.getRootId());
        result.setFullName(node.getFullName());
        result.setSpaceTypeId(node.getSpaceTypeId());
        result.setSpaceKind(node.getSpaceKind());
        result.setSpaceTypeName(node.getSpaceTypeName());
        result.setSpaceLocation(node.getSpaceLocation());
        result.setSortIndex(node.getSortIndex());
        result.setLeaf(node.getLeaf());
        result.setVersion(0L);
        return result;
    }


    @Getter
    @Setter
    public static class SpaceView {
        private String id, name, parentId, rootId, fullName, organizationId;
        private String spaceTypeId, spaceTypeName, spaceLocation;
        private String spaceKind;
        private Long sortIndex, version;
        private Boolean leaf;
        private Boolean customerBound;
        private List<SpaceView> children = new ArrayList<>();
    }
}
