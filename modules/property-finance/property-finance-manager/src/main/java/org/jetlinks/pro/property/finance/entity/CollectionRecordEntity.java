package org.jetlinks.pro.property.finance.entity;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import javax.persistence.*;

/** 一笔应收的一次催缴快照，保留催缴当时的欠费，不随以后缴费变化。 */
@Getter
@Setter
@EnableEntityEvent
@Table(name = "pm_fin_collection_record", indexes = {
    @Index(name = "idx_pm_fin_notice_scope", columnList = "projectId,spaceId,createTime")
})
public class CollectionRecordEntity extends FinanceEntity {
    @Column(length = 64, nullable = false) private String projectId;
    @Column(length = 64, nullable = false) private String spaceId;
    @Column(length = 64, nullable = false) private String receivableId;
    @Column(length = 128) private String billNo;
    @Column(length = 2000) private String fullName;
    @Column(length = 128) private String customerName;
    @Column(length = 128) private String subjectName;
    @Column(length = 32, nullable = false) private String amount;
    @Column(length = 32, nullable = false) private String method;
    @Column(length = 32, nullable = false) private String status;
}
