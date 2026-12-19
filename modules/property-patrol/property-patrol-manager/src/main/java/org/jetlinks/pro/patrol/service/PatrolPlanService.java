package org.jetlinks.pro.patrol.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveQuery;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.crud.service.GenericReactiveCrudService;
import org.jetlinks.pro.patrol.entity.PatrolPlanEntity;
import org.springframework.stereotype.Service;

import java.time.LocalDate;

/** 巡更计划持久化。对外写入统一经过配置入口校验。 */
@Service
public class PatrolPlanService extends GenericReactiveCrudService<PatrolPlanEntity, String> {
    public PatrolPlanService(ReactiveRepository<PatrolPlanEntity, String> repository) {
        super(repository);
    }

    ReactiveQuery<PatrolPlanEntity> generationCandidates(LocalDate date) {
        return createQuery().where(PatrolPlanEntity::isEnabled, true)
                .notNull(PatrolPlanEntity::getProjectId)
                .nest(n -> n.notNull(PatrolPlanEntity::getSchemeId)
                        .orNest().notNull(PatrolPlanEntity::getStandardId).notNull(PatrolPlanEntity::getRule).end())
                .nest(n -> n.isNull(PatrolPlanEntity::getEffectiveFrom).or().lte(PatrolPlanEntity::getEffectiveFrom, date))
                .nest(n -> n.isNull(PatrolPlanEntity::getEffectiveTo).or().gte(PatrolPlanEntity::getEffectiveTo, date));
    }
}
