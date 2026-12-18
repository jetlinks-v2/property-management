package org.jetlinks.pro.patrol.entity;

import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;
import org.jetlinks.pro.assets.annotation.Asset;

import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;

/** 同项目检查项库的分类；与点位分类独立。 */
@Getter
@Setter
@EnableEntityEvent
@Table(name = "pt_item_category", indexes = @Index(name = "pt_item_category_parent", columnList = "scopeKey,projectId,parentId"))
@Asset(type = "patrolItemCategory")
public class PatrolItemCategoryEntity extends PatrolRemovableConfigEntity {
    @Column(length = 64)
    @Size(max = 64)
    private String parentId;
}
