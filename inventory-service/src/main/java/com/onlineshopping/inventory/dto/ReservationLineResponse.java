package com.onlineshopping.inventory.dto;

import java.util.UUID;

public record ReservationLineResponse(UUID productId, long quantity) {
}
