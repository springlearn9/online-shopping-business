package com.onlineshopping.inventory.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.onlineshopping.inventory.entity.ReservationStatus;

public record ReservationResponse(UUID orderId, ReservationStatus status, Instant expiresAt,
        List<ReservationLineResponse> items) {
}
