package org.jetlinks.pro.property.base.entity;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import javax.persistence.Column;
import javax.persistence.Table;

/** 物业维护的空间用途。主键复用空间 ID，跨项目移动后须在新项目重新确认。 */
@Getter
@Setter
@EnableEntityEvent
@Table(name = "pm_space_profile")
public class PropertySpaceProfileEntity extends ArchiveEntity {
    @Column(length = 64, nullable = false)
    private String projectId;

    @Column(length = 64, nullable = false)
    private String spaceType;

    @Column
    private Integer floorNumber;
}
