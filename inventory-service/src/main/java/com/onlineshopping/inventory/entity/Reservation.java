package com.onlineshopping.inventory.entity;

import java.time.Instant;
import java.util.UUID;

public record Reservation(UUID orderId, ReservationStatus status, Instant expiresAt, Instant createdAt,
        Instant updatedAt) {
}
