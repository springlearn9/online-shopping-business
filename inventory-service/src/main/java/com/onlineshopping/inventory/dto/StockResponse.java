package com.onlineshopping.inventory.dto;

import java.time.Instant;
import java.util.UUID;

public record StockResponse(UUID productId, long availableQuantity, long reservedQuantity, Instant updatedAt) {
}
