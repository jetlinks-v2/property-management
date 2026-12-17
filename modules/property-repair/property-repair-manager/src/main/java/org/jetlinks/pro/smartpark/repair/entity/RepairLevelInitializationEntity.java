package org.jetlinks.pro.smartpark.repair.entity;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.api.crud.entity.GenericEntity;

import javax.persistence.Column;
import javax.persistence.Table;

/** 每个项目只初始化一次，后续移除等级不触发重新补齐。 */
@Getter
@Setter
@Table(name = "sp_repair_level_initialization")
public class RepairLevelInitializationEntity extends GenericEntity<String> {
    @Column(name = "application_id", length = 64, nullable = false)
    private String applicationId;

    @Column(name = "business_project_id", length = 64, nullable = false)
    private String businessProjectId;
}
