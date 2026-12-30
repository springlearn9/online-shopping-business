package com.onlineshopping.order.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.onlineshopping.order.entity.OrderStatus;

public record OrderResponse(
        UUID id,
        OrderStatus status,
        BigDecimal total,
        Instant reservationExpiresAt,
        Instant createdAt,
        Instant updatedAt,
        List<OrderLineResponse> items) {
}
