package org.jetlinks.pro.property.finance.entity;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import javax.persistence.Column;
import javax.persistence.Table;
import java.math.BigDecimal;

/** 一次柜台收款对应多条原始入账流水。批次金额只用于核对，不重复计入现金账。 */
@Getter
@Setter
@EnableEntityEvent
@Table(name = "pm_fin_aggregate_collection")
public class AggregateCollectionEntity extends FinanceEntity {
    @Column(length = 64, nullable = false)
    private String projectId;

    @Column(length = 64, nullable = false)
    private String spaceId;

    @Column(length = 64, nullable = false)
    private String requestFingerprint;

    @Column(precision = 20, scale = 2, nullable = false)
    private BigDecimal amount;

    @Column(length = 500000, nullable = false)
    private String resultJson;
}
