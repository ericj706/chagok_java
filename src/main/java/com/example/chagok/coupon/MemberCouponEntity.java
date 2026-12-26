package com.example.chagok.coupon;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
@Entity @Table(name="member_coupon", uniqueConstraints=@UniqueConstraint(name="uk_coupon_event_member", columnNames={"event_id","member_id"}),
    indexes=@Index(name="idx_coupon_member", columnList="member_id"))
@Getter @NoArgsConstructor(access=AccessLevel.PROTECTED)
public class MemberCouponEntity {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long couponId;
    @ManyToOne(fetch=FetchType.LAZY, optional=false) @JoinColumn(name="event_id", nullable=false) private CouponEventEntity event;
    @ManyToOne(fetch=FetchType.LAZY, optional=false) @JoinColumn(name="member_id", nullable=false) private com.example.chagok.member.model.entity.MemberEntity member;
    @Column(nullable=false, unique=true, length=80) private String couponCode;
    @Column(nullable=false, length=20) private String status;
    @Column(nullable=false) private Instant issuedAt;
    @Column(nullable=false) private Instant expiresAt;
    private Instant usedAt;
    private Long usedPaymentId;
    public MemberCouponEntity(CouponEventEntity event, com.example.chagok.member.model.entity.MemberEntity member, Instant at) {
        this.event=event; this.member=member; this.couponCode="FREE-"+java.util.UUID.randomUUID();
        this.status="ISSUED"; this.issuedAt=at; this.expiresAt=at.plus(java.time.Duration.ofDays(7));
    }
    public void use(Long paymentId, Instant at) { status="USED"; usedPaymentId=paymentId; usedAt=at; }
    public void restore() { status="ISSUED"; usedPaymentId=null; usedAt=null; }
}
