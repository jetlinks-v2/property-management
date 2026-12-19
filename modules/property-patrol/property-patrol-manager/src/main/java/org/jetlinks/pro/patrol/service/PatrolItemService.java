package org.jetlinks.pro.patrol.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.patrol.entity.PatrolItemEntity;
import org.springframework.stereotype.Service;

@Service
public class PatrolItemService extends PatrolRemovableConfigService<PatrolItemEntity> {
    public PatrolItemService(ReactiveRepository<PatrolItemEntity, String> repository) {
        super(repository);
    }
}
