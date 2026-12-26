package com.example.chagok.coupon;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
@Entity @Table(name="coupon_event") @Getter @NoArgsConstructor(access=AccessLevel.PROTECTED)
public class CouponEventEntity {
    @Id @Column(length=36) private String eventId;
    @Column(nullable=false, length=100) private String name;
    @Column(nullable=false) private int totalQuantity;
    @Column(nullable=false) private int issuedQuantity;
    @Column(nullable=false) private Instant startedAt;
    public CouponEventEntity(String id, String name, int quantity, Instant at) {
        this.eventId=id; this.name=name; this.totalQuantity=quantity; this.startedAt=at;
    }
    public void issue() { issuedQuantity++; }
}
