package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;
import static org.jetlinks.pro.property.finance.service.InvoiceCompanyService.*;

import lombok.RequiredArgsConstructor;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.ProjectSubjectEntity;
import org.jetlinks.pro.property.finance.entity.SubjectCategoryEntity;
import org.jetlinks.pro.property.finance.subject.SubjectCategoryInput;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.*;

@Service
@RequiredArgsConstructor
public class SubjectCategoryService {
    private final FinanceScope scope;
    private final ReactiveRepository<SubjectCategoryEntity, String> categories;
    private final ReactiveRepository<ProjectSubjectEntity, String> projectSubjects;

    public Flux<SubjectCategoryEntity> list(String projectId) {
        var query = new QueryParamEntity();
        query.setPaging(false);
        query.orderBy("sortIndex");
        query.orderBy("id");
        return scope.project(projectId, CrudAssetPermission.read)
                .thenMany(categories.createQuery().setParam(query).where("projectId", projectId)
                        .and("deleted", false).fetch());
    }

    // 按父目录和名称匹配，不跨项目复用节点。先锁住已有目录，再批量插入缺失节点。
    @Transactional
    public Mono<Integer> importPaths(String projectId, Map<String, Integer> paths) {
        var query = new QueryParamEntity();
        query.setPaging(false);
        query.setForUpdate(true);
        query.orderBy("id");
        return scope.project(projectId, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> categories.createQuery().setParam(query)
                        .where("projectId", projectId).and("deleted", false).fetch()
                        .collectMap(row -> row.getParentId() + "/" + row.getName(), SubjectCategoryEntity::getId)
                        .flatMap(existing -> {
                            var ids = new HashMap<String, String>();
                            var added = new ArrayList<SubjectCategoryEntity>();
                            paths.forEach((path, sort) -> {
                                int slash = path.lastIndexOf('/');
                                var parent = slash < 0 ? "" : ids.get(path.substring(0, slash));
                                var name = path.substring(slash + 1);
                                var id = existing.get(parent + "/" + name);
                                if (id == null) {
                                    var entity = validate(new SubjectCategoryInput(null, parent, name, sort));
                                    entity.setProjectId(projectId);
                                    id = UUID.randomUUID().toString();
                                    entity.setId(id);
                                    init(entity, auth);
                                    added.add(entity);
                                }
                                ids.put(path, id);
                            });
                            return added.isEmpty() ? Mono.just(0) : categories.insert(Flux.fromIterable(added))
                                    .thenReturn(added.size());
                        })).onErrorMap(SubjectService::duplicate);
    }

    @Transactional
    public Mono<SubjectCategoryEntity> create(String projectId, SubjectCategoryInput input) {
        return scope.project(projectId, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> Mono.defer(() -> {
                    var entity = validate(input);
                    entity.setProjectId(projectId);
                    entity.setId(UUID.randomUUID().toString());
                    init(entity, auth);
                    return (entity.getParentId().isEmpty() ? Mono.<SubjectCategoryEntity>empty()
                            : category(projectId, entity.getParentId(), true))
                            .then(categories.insert(entity)).thenReturn(entity);
                })).onErrorMap(SubjectService::duplicate);
    }

    @Transactional
    public Mono<SubjectCategoryEntity> update(String projectId, String id, SubjectCategoryInput input) {
        return scope.project(projectId, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> category(projectId, id, true).flatMap(old -> Mono.defer(() -> {
                    var next = validate(input);
                    if (input.version() == null || !input.version().equals(old.getVersion()))
                        return Mono.error(error("version_conflict", 409));
                    if (!old.getParentId().equals(next.getParentId()))
                        return Mono.error(error("category_parent_immutable", 400));
                    return audit(categories.createUpdate(), auth, old.getVersion())
                            .set("name", next.getName()).set("nameKey", next.getNameKey())
                            .set("sortIndex", next.getSortIndex()).where("id", id)
                            .and("projectId", projectId).and("version", old.getVersion())
                            .and("deleted", false).execute().flatMap(SubjectService::changed)
                            .then(category(projectId, id, false));
                }))).onErrorMap(SubjectService::duplicate);
    }

    @Transactional
    public Mono<Void> delete(String projectId, String id, long version) {
        return scope.project(projectId, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> category(projectId, id, true).flatMap(old -> {
                    if (old.getVersion() != version) return Mono.error(error("version_conflict", 409));
                    return categories.createQuery().where("projectId", projectId).and("parentId", id)
                            .and("deleted", false).count().flatMap(SubjectService::unreferenced)
                            .then(projectSubjects.createQuery().where("projectId", projectId)
                                    .and("categoryId", id).and("deleted", false).count())
                            .flatMap(SubjectService::unreferenced)
                            .then(audit(categories.createUpdate(), auth, version).set("deleted", true)
                                    .setNull("nameKey").set("deletedTime", System.currentTimeMillis())
                                    .where("id", id).and("projectId", projectId).and("version", version)
                                    .and("deleted", false).execute().flatMap(SubjectService::changed));
                }));
    }

    Mono<SubjectCategoryEntity> category(String projectId, String id, boolean lock) {
        var query = new QueryParamEntity();
        query.setForUpdate(lock);
        return scope.project(projectId, CrudAssetPermission.read)
                .then(categories.createQuery().setParam(query).where("id", id).and("projectId", projectId)
                        .and("deleted", false).fetchOne())
                .switchIfEmpty(Mono.error(error("category_not_found", 404)));
    }

    public Mono<List<String>> descendants(String projectId, String id) {
        if (id == null || id.isBlank()) return Mono.just(List.of());
        return category(projectId, id, false).thenMany(list(projectId)).collectList().map(rows -> {
            var children = new HashMap<String, List<String>>();
            for (var row : rows) children.computeIfAbsent(row.getParentId(), key -> new ArrayList<>()).add(row.getId());
            var result = new LinkedHashSet<String>();
            var pending = new ArrayDeque<String>();
            pending.add(id);
            while (!pending.isEmpty()) {
                var next = pending.removeFirst();
                if (result.add(next)) pending.addAll(children.getOrDefault(next, List.of()));
            }
            return List.copyOf(result);
        });
    }

    private SubjectCategoryEntity validate(SubjectCategoryInput input) {
        if (input == null
                || input.name() == null
                || input.name().isBlank()
                || input.name().trim().length() > 100
                || input.name().contains("/")
                || (input.parentId() != null && input.parentId().length() > 64)
                || (input.sortIndex() != null && input.sortIndex() < 0))
            throw error("category_invalid", 400);
        var entity = new SubjectCategoryEntity();
        entity.setParentId(input.parentId() == null ? "" : input.parentId());
        entity.setName(input.name().trim());
        entity.setNameKey(entity.getName());
        entity.setSortIndex(input.sortIndex() == null ? 0 : input.sortIndex());
        return entity;
    }
}
