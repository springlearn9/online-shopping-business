package com.onlineshopping.order.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderRecord(
        UUID id,
        UUID userId,
        String idempotencyKey,
        OrderStatus status,
        ReservationState reservationState,
        PaymentOutcome paymentOutcome,
        boolean refundRequired,
        boolean cartClearPending,
        Instant reservationExpiresAt,
        BigDecimal total,
        Instant createdAt,
        Instant updatedAt,
        List<OrderLine> items) {
}
