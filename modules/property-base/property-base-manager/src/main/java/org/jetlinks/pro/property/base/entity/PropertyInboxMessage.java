package org.jetlinks.pro.property.base.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.api.crud.entity.GenericEntity;

@Getter
@Setter
@Table(name = "pm_message_inbox", indexes = {
    @Index(name = "idx_pm_inbox_time", columnList = "tenantId,applicationId,projectId,receiverType,receiverId,createTime,id"),
    @Index(name = "idx_pm_inbox_read", columnList = "tenantId,applicationId,projectId,receiverType,receiverId,readTime")
})
public class PropertyInboxMessage extends GenericEntity<String> {
    @JsonIgnore @Column(length=64,nullable=false) private String tenantId;
    @JsonIgnore @Column(length=64,nullable=false) private String applicationId;
    @Column(length=64,nullable=false) private String projectId;
    @Column(length=16,nullable=false) private String receiverType;
    @JsonIgnore @Column(length=64,nullable=false) private String receiverId;
    @Column(length=64,nullable=false) private String module;
    @Column(length=16,nullable=false) private String category;
    @JsonIgnore @Column(length=256,nullable=false) private String eventId;
    @Column(length=256,nullable=false) private String title;
    @Column(length=8000,nullable=false) private String content;
    @Column(length=64) private String businessType;
    @Column(length=128) private String businessId;
    @Column(length=64) private String spaceId;
    @JsonIgnore @Column(length=256) private String assetId;
    @JsonIgnore @Column(nullable=false) private Boolean deleted = false;
    @Column(nullable=false) private Long createTime;
    @Column private Long readTime;
}
