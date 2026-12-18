package org.jetlinks.pro.smartpark.repair.entity;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.api.crud.entity.GenericEntity;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import javax.persistence.Column;
import javax.persistence.Table;

/** 同一异常打卡只关联一张报事工单。 */
@Getter
@Setter
@EnableEntityEvent
@Table(name = "sp_repair_patrol_link")
public class PatrolRepairLinkEntity extends GenericEntity<String> {
    @Column(length = 64, nullable = false, updatable = false)
    private String targetApplicationId;
    @Column(length = 64)
    private String orderId;
    @Column(length = 500, updatable = false)
    private String note;
}
