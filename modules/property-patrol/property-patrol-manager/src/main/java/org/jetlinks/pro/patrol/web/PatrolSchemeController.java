package org.jetlinks.pro.patrol.web;

import org.hswebframework.ezorm.rdb.executor.wrapper.ResultWrappers;
import org.hswebframework.ezorm.rdb.operator.dml.query.SelectColumn;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.annotation.DeleteAction;
import org.jetlinks.pro.assets.AssetsHolder;
import org.hswebframework.web.authorization.annotation.Resource;
import org.jetlinks.pro.assets.annotation.AssetsController;
import org.jetlinks.pro.patrol.asset.PatrolAssetType;
import org.jetlinks.pro.patrol.entity.PatrolSchemeEntity;
import org.jetlinks.pro.patrol.service.PatrolPlanService;
import org.jetlinks.pro.patrol.service.PatrolConfigDeletionService;
import org.jetlinks.pro.patrol.service.PatrolConfigurationValidator;
import org.jetlinks.pro.patrol.service.PatrolSchemeService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;

@RestController
@RequestMapping("/park/patrol/schemes")
@Resource(id = "patrol-scheme", name = "巡更方案")
public class PatrolSchemeController extends PatrolConfigController<PatrolSchemeEntity> {
    private final PatrolConfigDeletionService deletion;
    private final PatrolPlanService plans;

    public PatrolSchemeController(PatrolSchemeService service, PatrolConfigurationValidator validator,
                                  PatrolConfigDeletionService deletion, PatrolPlanService plans) {
        super(service, validator, PatrolAssetType.patrolScheme);
        this.deletion = deletion;
        this.plans = plans;
    }

    @Override
    public Mono<PagerResult<PatrolSchemeEntity>> queryPager(QueryParamEntity query) {
        return super.queryPager(query).flatMap(this::fillCounts);
    }

    @Override
    public Mono<PagerResult<PatrolSchemeEntity>> queryPager(Mono<QueryParamEntity> query) {
        return super.queryPager(query).flatMap(this::fillCounts);
    }

    @Override
    public Mono<PatrolSchemeEntity> getById(String id) {
        return super.getById(id).flatMap(scheme -> fillCounts(List.of(scheme)).thenReturn(scheme));
    }

    private Mono<PagerResult<PatrolSchemeEntity>> fillCounts(PagerResult<PatrolSchemeEntity> page) {
        return fillCounts(page.getData()).thenReturn(page);
    }

    private Mono<Void> fillCounts(List<PatrolSchemeEntity> schemes) {
        if (schemes.isEmpty() || schemes.stream().anyMatch(scheme -> scheme.getId() == null)) return Mono.empty();
        // 一个点位跨分类或角色指派同一方案只计一次；不可通过汇总读到无权点位或指派。
        var query = QueryParamEntity.newQuery().in("schemeId", schemes.stream().map(PatrolSchemeEntity::getId).toList())
                .is("enabled", true).getParam();
        query.setPaging(false);
        return AssetsHolder.injectQueryParam(query, PatrolAssetType.patrolPlan, "id")
                .flatMap(scoped -> AssetsHolder.injectQueryParam(scoped, PatrolAssetType.patrolPoint, "pointId"))
                .flatMapMany(scoped -> plans.getRepository().nativeQuery().setParam(scoped)
                        .select(SelectColumn.of("schemeId", "schemeId"))
                        .groupBy(SelectColumn.of("schemeId"), SelectColumn.of("pointId"))
                        .fetch(ResultWrappers.map()).reactive())
                .collect(HashMap<String, Long>::new, (counts, row) -> counts.merge((String) row.get("schemeId"), 1L, Long::sum))
                .doOnNext(counts -> schemes.forEach(scheme ->
                        scheme.setBoundPointCount(counts.getOrDefault(scheme.getId(), 0L))))
                .then();
    }

    @DeleteMapping("/{id}")
    @DeleteAction
    @AssetsController(ignore = true)
    public Mono<Void> delete(@PathVariable String id) {
        return deletion.delete(PatrolAssetType.patrolScheme, id);
    }
}
