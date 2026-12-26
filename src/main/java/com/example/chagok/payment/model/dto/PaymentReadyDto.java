package com.example.chagok.payment.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import com.example.chagok.payment.model.entity.PaymentEntity;

// 결제 준비 응답: 토스 결제위젯 requestPayment()에 그대로 넘기는 값
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentReadyDto {

    private Long memberCouponId;
    private int discountAmount;
    private int originalAmount;
    private boolean settled;
    private String orderId;       // 주문번호 = 멱등키 (서버 발급)
    private String orderName;     // 결제창에 보이는 이름 (예: 차곡 주차요금 12가3456)
    private int amount;           // 서버가 계산한 금액
    private String customerKey;   // 토스 위젯용 회원 구분값 (예: member-2)

    public static PaymentReadyDto from(PaymentEntity payment, String customerKey) {
        return PaymentReadyDto.builder()
                .memberCouponId(payment.getMemberCouponId())
                .discountAmount(payment.getDiscountAmount() == null ? 0 : payment.getDiscountAmount())
                .originalAmount(payment.getOriginalAmount() == null ? payment.getAmount() : payment.getOriginalAmount())
                .settled(payment.isDone())
                .orderId(payment.getOrderId())
                .orderName(payment.getOrderName())
                .amount(payment.getAmount())
                .customerKey(customerKey)
                .build();
    }
}