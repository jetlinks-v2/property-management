package org.jetlinks.pro.property.base.entity;

import lombok.Getter;
import lombok.Setter;

import org.hswebframework.web.api.crud.entity.GenericEntity;

import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;

/** 只存脱敏号码与投递快照，不把网关受理解释为用户送达。 */
@Getter
@Setter
@Table(
        name = "pm_message_delivery",
        indexes = @Index(name = "idx_pm_msg_batch", columnList = "batchId"))
public class MessageDelivery extends GenericEntity<String> {
    @Column(length = 64)
    private String batchId;

    @Column(length = 64)
    private String spaceId;

    @Column(length = 128)
    private String customerName;

    @Column(length = 64)
    private String phone;

    @Column(length = 2048)
    private String house;

    @Column(length = 4096)
    private String content;

    @Column(length = 16)
    private String channel;

    @Column(length = 32)
    private String status;

    @Column(length = 128)
    private String reference;

    @Column private Integer units;
    @Column private Long createTime;
}
