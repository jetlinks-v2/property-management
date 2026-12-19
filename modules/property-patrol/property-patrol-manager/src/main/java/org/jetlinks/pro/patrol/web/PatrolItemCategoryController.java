package org.jetlinks.pro.patrol.web;

import org.hswebframework.web.authorization.annotation.DeleteAction;
import org.hswebframework.web.authorization.annotation.Resource;
import org.jetlinks.pro.assets.annotation.AssetsController;
import org.jetlinks.pro.patrol.asset.PatrolAssetType;
import org.jetlinks.pro.patrol.entity.PatrolItemCategoryEntity;
import org.jetlinks.pro.patrol.service.PatrolConfigDeletionService;
import org.jetlinks.pro.patrol.service.PatrolConfigurationValidator;
import org.jetlinks.pro.patrol.service.PatrolItemCategoryService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/park/patrol/item-categories")
@Resource(id = "patrol-item-category", name = "巡更检查项分类")
public class PatrolItemCategoryController extends PatrolConfigController<PatrolItemCategoryEntity> {
    private final PatrolConfigDeletionService deletion;

    public PatrolItemCategoryController(PatrolItemCategoryService service, PatrolConfigurationValidator validator,
                              PatrolConfigDeletionService deletion) {
        super(service, validator, PatrolAssetType.patrolItemCategory);
        this.deletion = deletion;
    }

    @DeleteMapping("/{id}")
    @DeleteAction
    @AssetsController(ignore = true)
    public Mono<Void> delete(@PathVariable String id) {
        return deletion.delete(PatrolAssetType.patrolItemCategory, id);
    }
}
