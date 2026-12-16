package org.jetlinks.pro.property.finance.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import javax.persistence.*;

@Getter
@Setter
@EnableEntityEvent
@Table(name = "pm_fin_receipt_book_event", indexes = @Index(name = "idx_fin_book_events", columnList = "bookId,createTime"))
public class ReceiptBookEventEntity extends FinanceEntity {
    @JsonIgnore
    @Column(length = 64, nullable = false)
    private String tenantId;
    @Column(length = 64, nullable = false)
    private String projectId;
    @Column(length = 64)
    private String bookId;
    @Column(length = 20)
    private String action;
    @Column(length = 1000)
    private String note;
    @Column
    private Long blankStart;
    @Column
    private Long blankEnd;
}
