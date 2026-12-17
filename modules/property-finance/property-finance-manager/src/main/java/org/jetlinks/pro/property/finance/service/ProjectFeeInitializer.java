package org.jetlinks.pro.property.finance.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.space.ProjectInitializer;
import org.jetlinks.pro.property.finance.calculation.ChargeFormulaParser;
import org.jetlinks.pro.property.finance.entity.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

import java.util.*;

import static org.jetlinks.pro.property.finance.service.ProjectFeeDefaults.*;

/** 新根节点由空间同步事务串行创建。手工补充需要项目写权限，不修改已有或已删除的内置记录。 */
@Service
@RequiredArgsConstructor
public class ProjectFeeInitializer implements ProjectInitializer {
    private final ReactiveRepository<SubjectCategoryEntity, String> categories;
    private final ReactiveRepository<SubjectEntity, String> subjects;
    private final ReactiveRepository<ProjectSubjectEntity, String> links;
    private final ReactiveRepository<StandardEntity, String> standards;
    private final ChargeFormulaParser parser;
    private final FinanceScope scope;

    public record Result(int categories, int subjects, int standards, List<String> conflicts) {}

    @Override
    @Transactional
    public Mono<Void> initializeProject(String project) {
        return fill(project).then();
    }

    @Transactional
    public Mono<Result> supplement(String project) {
        return scope.project(project, CrudAssetPermission.save).then(Mono.defer(() -> fill(project)));
    }

    private Mono<Result> fill(String project) {
        return categories.createQuery().where("projectId", project).and("parentId", "").fetch().collectList()
                .flatMap(dirs -> links.createQuery().where("projectId", project).fetch().collectList()
                        .flatMap(issued -> {
                            var ids = issued.stream().map(ProjectSubjectEntity::getSubjectId).toList();
                            Mono<List<SubjectEntity>> existing = ids.isEmpty() ? Mono.just(List.of())
                                    : subjects.createQuery().in("id", ids).fetch().collectList();
                            return existing.flatMap(items -> standards.createQuery().where("projectId", project)
                                    .fetch().collectList().flatMap(rows -> insert(project, dirs, issued, items, rows)));
                        }));
    }

    private Mono<Result> insert(String project, List<SubjectCategoryEntity> dirs, List<ProjectSubjectEntity> issued,
                                List<SubjectEntity> items, List<StandardEntity> rows) {
        var addedDirs = new ArrayList<SubjectCategoryEntity>();
        var addedItems = new ArrayList<SubjectEntity>();
        var addedLinks = new ArrayList<ProjectSubjectEntity>();
        var addedRows = new ArrayList<StandardEntity>();
        var conflicts = new ArrayList<String>();
        var byName = new HashMap<String, SubjectCategoryEntity>();
        for (String name : DIRECTORIES) {
            String key = id(project, "category", name);
            var dir = dirs.stream().filter(d -> key.equals(d.getId())).findFirst()
                    .orElseGet(() -> dirs.stream().filter(d -> !d.getDeleted() && name.equals(d.getName()))
                            .findFirst().orElse(null));
            if (dir == null) {
                dir = init(new SubjectCategoryEntity(), key);
                dir.setProjectId(project);
                dir.setName(name);
                dir.setNameKey(name);
                dir.setParentId("");
                dir.setSortIndex((DIRECTORIES.indexOf(name) + 1) * 10);
                addedDirs.add(dir);
            }
            if (!dir.getDeleted()) byName.put(name, dir);
        }
        for (Item item : ITEMS) {
            String key = id(project, "subject", item.key());
            var link = issued.stream().filter(r -> !r.getDeleted() && item.key().equals(r.getBuiltinCode()))
                    .findFirst().orElseGet(() -> issued.stream().filter(r -> key.equals(r.getSubjectId()))
                            .findFirst().orElse(null));
            var subjectId = link == null ? key : link.getSubjectId();
            var subject = items.stream().filter(s -> subjectId.equals(s.getId())).findFirst().orElse(null);
            if (link == null) {
                var dir = byName.get(item.directory());
                if (dir == null || items.stream().anyMatch(s -> !s.getDeleted() && item.name().equals(s.getName())
                        && issued.stream().anyMatch(r -> !r.getDeleted() && s.getId().equals(r.getSubjectId())))) {
                    conflicts.add(item.name());
                    continue;
                }
                subject = init(new SubjectEntity(), key);
                subject.setProjectId(project);
                subject.setBuiltinCode(item.key());
                subject.setName(item.name());
                subject.setNameKey(item.name());
                subject.setCode("KM" + key.replace("-", "").substring(0, 16).toUpperCase(Locale.ROOT));
                subject.setEnabled(true);
                subject.setFeeType(item.type());
                subject.setArrearsConfigId("");
                addedItems.add(subject);
                link = init(new ProjectSubjectEntity(), id(project, "link", item.key()));
                link.setSubjectId(key);
                link.setProjectId(project);
                link.setCategoryId(dir.getId());
                link.setInvoiceEnabled(false);
                addedLinks.add(link);
            }
            if (link.getDeleted() || subject == null || subject.getDeleted()) continue;
            for (Price price : PRICES) {
                if (!price.subject().equals(item.key())) continue;
                if (rows.stream().anyMatch(r -> price.matches(r)
                        || (!r.getDeleted() && subjectId.equals(r.getSubjectId()) && price.name().equals(r.getStandardName()))))
                    continue;
                var standard = standard(parser, price, subject, link);
                if (Boolean.TRUE.equals(link.getInvoiceEnabled())) {
                    standard.setCompanyId(link.getCompanyId());
                    standard.setTaxItemId(link.getTaxItemId());
                    standard.setTaxSnapshotJson(link.getTaxSnapshotJson());
                }
                addedRows.add(standard);
            }
        }
        return batch(categories, addedDirs).then(batch(subjects, addedItems))
                .then(batch(links, addedLinks)).then(batch(standards, addedRows))
                .thenReturn(new Result(addedDirs.size(), addedItems.size(), addedRows.size(), conflicts));
    }

    private static <T extends FinanceEntity> Mono<Void> batch(ReactiveRepository<T, String> repository, List<T> rows) {
        return rows.isEmpty() ? Mono.empty() : repository.insertBatch(rows).then();
    }
}
