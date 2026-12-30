package com.onlineshopping.order.dto;

import java.util.List;
import java.util.UUID;

public record ReservationRequest(UUID orderId, List<ReservationLine> items) {
    public record ReservationLine(UUID productId, long quantity) {
    }
}
