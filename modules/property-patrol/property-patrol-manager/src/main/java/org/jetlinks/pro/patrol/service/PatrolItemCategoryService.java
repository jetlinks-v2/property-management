package org.jetlinks.pro.patrol.service;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.patrol.entity.PatrolItemCategoryEntity;
import org.springframework.stereotype.Service;

@Service
public class PatrolItemCategoryService extends PatrolRemovableConfigService<PatrolItemCategoryEntity> {
    public PatrolItemCategoryService(ReactiveRepository<PatrolItemCategoryEntity, String> repository) {
        super(repository);
    }
}
