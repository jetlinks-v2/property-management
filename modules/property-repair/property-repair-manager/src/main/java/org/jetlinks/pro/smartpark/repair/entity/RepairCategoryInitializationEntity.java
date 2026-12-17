package org.jetlinks.pro.smartpark.repair.entity;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.api.crud.entity.GenericEntity;

import javax.persistence.Column;
import javax.persistence.Table;

/** 单独保存初始化记录，分类被删除后也不会恢复默认值。 */
@Getter
@Setter
@Table(name = "sp_repair_category_initialization")
public class RepairCategoryInitializationEntity extends GenericEntity<String> {
    @Column(length = 64, nullable = false)
    private String applicationId;

    @Column(length = 64, nullable = false)
    private String businessProjectId;
}
