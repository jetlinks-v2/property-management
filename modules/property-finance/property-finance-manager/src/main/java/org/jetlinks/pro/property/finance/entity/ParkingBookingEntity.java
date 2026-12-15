package org.jetlinks.pro.property.finance.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.math.BigDecimal;
import javax.persistence.*;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Table(name = "pm_fin_parking_booking", indexes = {
    @Index(name = "idx_pm_fin_park_plate", columnList = "projectId,plate,startsOn"),
    @Index(name = "idx_pm_fin_park_space", columnList = "projectId,garage,slot,startsOn")
})
public class ParkingBookingEntity extends FinanceEntity {
    @Column(length = 64, nullable = false) private String projectId;
    @Column(length = 64, nullable = false) private String spaceId;
    @Column(length = 2000, nullable = false) private String fullName;
    @Column(length = 128, nullable = false) private String customerName;
    @Column(length = 64, nullable = false) private String customerId;
    @Column(length = 32, nullable = false) private String phone;
    @Column(length = 16, nullable = false) private String plate;
    @Column(length = 64) private String garageId;
    @Column(length = 64) private String slotId;
    @Column(length = 128, nullable = false) private String garage;
    @Column(length = 128) private String slot;
    @Column(length = 16, nullable = false) private String kind;
    @Column(length = 24) private String color;
    @Column(length = 80) private String model;
    @Column(length = 10, nullable = false) private String startsOn;
    @Column(length = 10) private String endsOn;
    @Column private Integer months;
    @Column(length = 16) private String enteredAt;
    @Column(length = 16) private String exitedAt;
    @Column private Long parkingMinutes;
    @Column(precision = 18, scale = 2)
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal unitPrice;
    @Column(length = 10) private String terminatedOn;
    @Column(length = 64) private String receivableId;
    @Column(length = 40) private String billNo;
    @JsonIgnore
    @Column(length = 64, nullable = false) private String fingerprint;
    @Column(precision = 18, scale = 2, nullable = false)
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal amount;
}
