package org.jetlinks.pro.property.finance.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import javax.persistence.*;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Table(name = "pm_fin_parking_change", indexes = {
    @Index(name = "idx_pm_fin_park_change", columnList = "projectId,kind,createTime"),
    @Index(name = "idx_pm_fin_park_reserve", columnList = "projectId,garage,slot")
})
public class ParkingChangeEntity extends FinanceEntity {
    @Column(length = 64, nullable = false) private String projectId;
    @Column(length = 64, nullable = false) private String spaceId;
    @Column(length = 64, nullable = false) private String bookingId;
    @Column(length = 128, nullable = false) private String customerName;
    @Column(length = 16, nullable = false) private String plate;
    @Column(length = 16, nullable = false) private String kind;
    @Column(length = 64) private String garageId;
    @Column(length = 64) private String slotId;
    @Column(length = 128, nullable = false) private String garage;
    @Column(length = 128, nullable = false) private String slot;
    @Column(length = 64) private String targetGarageId;
    @Column(length = 64) private String targetSlotId;
    @Column(length = 128) private String targetGarage;
    @Column(length = 128) private String targetSlot;
    @Column(nullable = false) private boolean releaseOriginal;
    @Column(length = 10) private String retainThrough;
    @Column(length = 240) private String reason;
    @JsonIgnore
    @Column(length = 64, nullable = false) private String fingerprint;
}
