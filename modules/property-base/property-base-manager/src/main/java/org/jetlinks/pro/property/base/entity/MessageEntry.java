package org.jetlinks.pro.property.base.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.Getter;
import lombok.Setter;

import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;

/** 项目消息配置、定时计划和批次。内容按 kind 解码，独立状态与时间列用于条件更新和抢占。 */
@Getter
@Setter
@EnableEntityEvent
@Table(
        name = "pm_message_entry",
        indexes = {
            @Index(name = "idx_pm_msg_project", columnList = "projectId,kind,deleted"),
            @Index(name = "idx_pm_msg_due", columnList = "status,nextTime,deleted")
        })
public class MessageEntry extends ArchiveEntity {
    @Column(length = 64, nullable = false)
    private String projectId;

    @JsonIgnore
    @Column(length = 64, nullable = false)
    private String tenantId;

    @JsonIgnore
    @Column(length = 64, nullable = false)
    private String applicationId;

    @Column(length = 20, nullable = false)
    private String kind;

    @Column(length = 20, nullable = false)
    private String status;

    @Column(length = 120, nullable = false)
    private String name;

    @Column(length = 16) private String scene;
    @Column(length = 20) private String channels;
    @Column private Long nextTime;
    @Column private Integer recipients;
    @Column private Integer smsCount;

    @Column(length = 100)
    private String reason;

    @JsonIgnore
    @Column(length = 1000000)
    private String payload;
}
