package org.jetlinks.pro.property.finance.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import javax.persistence.*;

@Getter
@Setter
@EnableEntityEvent
@Table(name = "pm_fin_receipt_book", indexes = @Index(name = "uk_fin_book_code", columnList = "tenantId,projectId,code", unique = true))
public class ReceiptBookEntity extends FinanceEntity {
    @JsonIgnore
    @Column(length = 64, nullable = false)
    private String tenantId;
    @Column(length = 64, nullable = false)
    private String projectId;
    @Column(length = 80)
    private String code;
    @Column
    private Long firstNumber;
    @Column
    private Long lastNumber;
    @Column
    private Integer digits;
    @Column(length = 16)
    private String state;
    @Column(length = 100)
    private String holder;
    @Column(length = 240)
    private String note;
}
