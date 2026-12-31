package com.onlineshopping.payment.dto;

import java.math.BigDecimal;
import java.util.UUID;

import com.onlineshopping.payment.entity.PaymentOutcome;

public record PaymentResponse(
        UUID id,
        UUID orderId,
        BigDecimal amount,
        PaymentOutcome outcome,
        boolean callbackPending,
        boolean refundRequired,
        boolean refunded) {
}
