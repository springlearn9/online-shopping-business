package com.onlineshopping.payment.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentRecord(
        UUID id,
        UUID userId,
        UUID orderId,
        String idempotencyKey,
        BigDecimal amount,
        PaymentOutcome outcome,
        boolean callbackPending,
        boolean refundRequired,
        boolean refunded,
        Instant createdAt,
        Instant updatedAt) {
}
