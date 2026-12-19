package org.jetlinks.pro.patrol.service;

import lombok.AllArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.ReactiveAuthenticationHolder;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.core.trace.MonoTracer;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.patrol.asset.PatrolAssetType;
import org.jetlinks.pro.patrol.entity.*;
import org.jetlinks.pro.patrol.integration.PatrolProjectContext;
import org.jetlinks.pro.patrol.integration.PatrolScope;
import org.jetlinks.pro.patrol.integration.SaasPersonDirectory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.*;

/** 先完成文件与人员校验，再在同一事务内停用本月旧排班、写入新排班及资产绑定。 */
@Service
@AllArgsConstructor
public class PatrolRosterImportService {
    private final PatrolRosterService rosters;
    private final PatrolConfigurationValidator validator;
    private final SaasPersonDirectory people;
    private final PatrolScope scope;
    private final ReactiveRepository<PatrolRosterMonthEntity, String> months;
    private final TransactionalOperator transaction;

    public Mono<byte[]> template(YearMonth month) {
        return projectId().then(projectPeople())
                .flatMap(directory -> Mono.fromCallable(() -> PatrolRosterWorkbook.template(month, directory.values().stream()
                                .map(SaasPersonDirectory.Person::name)
                                .filter(name -> name != null && !name.isBlank())
                                .sorted().toList()))
                        .subscribeOn(Schedulers.boundedElastic()));
    }

    private Mono<String> projectId() {
        return PatrolProjectContext.current().map(context -> context.projectForWrite(null));
    }

    /** 共用受当前项目、应用及用户资产权限约束的员工目录。 */
    private Mono<Map<String, SaasPersonDirectory.Person>> projectPeople() {
        var first = QueryParamEntity.newQuery().getParam(); first.setPageSize(200);
        return people.query(first).expand(page -> {
            if (page.getTotal() > PatrolRosterWorkbook.MAX_ROWS) return Mono.error(PatrolRosterWorkbook.invalid());
            int nextIndex = page.getPageIndex() + 1;
            if ((long) nextIndex * 200 >= page.getTotal()) return Mono.empty();
            var next = first.clone(); next.setPageIndex(nextIndex); return people.query(next);
        }).flatMapIterable(page -> page.getData())
                .collectMap(SaasPersonDirectory.Person::id);
    }

    public Mono<Integer> importMonth(YearMonth month, byte[] bytes) {
        return projectId()
                .then(Mono.fromCallable(() -> PatrolRosterWorkbook.read(bytes, month)))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(rows -> validateRows(rows).then(replaceMonth(month, rows)))
                .as(MonoTracer.create("/patrol/rosters/import"));
    }

    private Mono<Void> validateRows(List<PatrolRosterEntity> rows) {
        if (rows.isEmpty()) return Mono.empty();
        return projectPeople().flatMap(directory -> {
            Map<String, List<SaasPersonDirectory.Person>> byName = new HashMap<>();
            for (var person : directory.values()) {
                if (person.name() == null || person.name().isBlank()) continue;
                byName.computeIfAbsent(person.name().trim(), ignore -> new ArrayList<>()).add(person);
            }
            Map<String, PatrolRosterEntity> subjects = new LinkedHashMap<>();
            for (var row : rows) {
                String name = row.getUserName();
                var matches = byName.get(name);
                if (matches == null) return Mono.error(new BusinessException("error.patrol.roster.employee_not_found", 400, name));
                if (matches.size() != 1) return Mono.error(new BusinessException("error.patrol.roster.employee_ambiguous", 400, name));
                var person = matches.get(0);
                row.setUserId(person.id());
                row.setUserName(person.name());
                subjects.putIfAbsent(person.id(), row);
            }
            return Flux.fromIterable(subjects.values()).concatMap(validator::validate).then();
        });
    }

    private Mono<Integer> replaceMonth(YearMonth month, List<PatrolRosterEntity> rows) {
        return scope.current().zipWith(ReactiveAuthenticationHolder.get()).flatMap(pair -> {
            String key = pair.getT1().key(), user = pair.getT2().getUser().getId();
            long now = System.currentTimeMillis();
            rows.forEach(row -> {
                row.setId(UUID.randomUUID().toString()); row.setScopeKey(key);
                row.setCreatorId(user); row.setModifierId(user);
                row.setCreatorName(java.util.Objects.requireNonNullElse(pair.getT2().getUser().getName(), "")); row.setModifierName(row.getCreatorName()); row.setCreateTime(now); row.setModifyTime(now);
                row.setDescription(""); row.setExtensions(new HashMap<>());
            });
            String projectId = rows.isEmpty() ? null : rows.get(0).getProjectId();
            return PatrolProjectContext.current().map(context -> context.projectForWrite(projectId))
                    .flatMap(selectedProject -> {
                        rows.forEach(row -> row.setProjectId(selectedProject));
                        return lockMonth(key + "|" + selectedProject, month)
                            .thenMany(rosters.createQuery().where(PatrolRosterEntity::getScopeKey, key)
                                    .and(PatrolRosterEntity::getProjectId, selectedProject)
                                    .and(PatrolRosterEntity::getBusinessDate, "gte", month.atDay(1))
                                    .and(PatrolRosterEntity::getBusinessDate, "lte", month.atEndOfMonth())
                                    .and(PatrolRosterEntity::isEnabled, true).fetch())
                            // 整月替换必须拥有全部既有排班的 save；不把看不见的排班静默覆盖。
                            .concatMap(row -> AssetsHolder.assertPermission(PatrolAssetType.patrolRoster, row.getId(), CrudAssetPermission.save))
                            .then(rosters.createUpdate().set(PatrolRosterEntity::isEnabled, false)
                                    .set(PatrolRosterEntity::getModifierId, user).set(PatrolRosterEntity::getModifyTime, now)
                                    .set(PatrolRosterEntity::getModifierName, java.util.Objects.requireNonNullElse(pair.getT2().getUser().getName(), ""))
                                    .where(PatrolRosterEntity::getScopeKey, key)
                                    .and(PatrolRosterEntity::getProjectId, selectedProject)
                                    .and(PatrolRosterEntity::getBusinessDate, "gte", month.atDay(1))
                                    .and(PatrolRosterEntity::getBusinessDate, "lte", month.atEndOfMonth())
                                    .and(PatrolRosterEntity::isEnabled, true).execute())
                            .then(rows.isEmpty() ? Mono.empty() : rosters.insertBatch(Flux.fromIterable(rows).buffer(200)).then())
                            .thenMany(AssetsHolder.bindAssets(Flux.fromIterable(rows), PatrolAssetType.patrolRoster, PatrolRosterEntity::getId))
                            .then(Mono.just(rows.size()));
                    });
        }).as(transaction::transactional);
    }

    private Mono<Void> lockMonth(String key, YearMonth month) {
        String id = UUID.nameUUIDFromBytes((key + "|" + month).getBytes(StandardCharsets.UTF_8)).toString();
        return months.findById(id).flatMap(old -> months.createUpdate()
                .set(PatrolRosterMonthEntity::getVersion, old.getVersion() + 1)
                .where(PatrolRosterMonthEntity::getId, id).and(PatrolRosterMonthEntity::getVersion, old.getVersion())
                .execute().flatMap(count -> count == 1 ? Mono.just(true)
                        : Mono.error(new BusinessException("error.patrol.roster.concurrent"))))
                .switchIfEmpty(Mono.defer(() -> {
                    var marker = new PatrolRosterMonthEntity(); marker.setId(id); marker.setVersion(1);
                    return months.insert(marker).thenReturn(true);
                })).then();
    }
}
