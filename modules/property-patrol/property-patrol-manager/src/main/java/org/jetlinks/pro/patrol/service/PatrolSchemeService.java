package org.jetlinks.pro.patrol.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.patrol.entity.PatrolSchemeEntity;
import org.springframework.stereotype.Service;

@Service
public class PatrolSchemeService extends PatrolRemovableConfigService<PatrolSchemeEntity> {
    public PatrolSchemeService(ReactiveRepository<PatrolSchemeEntity, String> repository) {
        super(repository);
    }
}
