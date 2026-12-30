package com.onlineshopping.order.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ReservationResponse(UUID orderId, String status, Instant expiresAt, List<ReservationLine> items) {
    public record ReservationLine(UUID productId, long quantity) {
    }
}
