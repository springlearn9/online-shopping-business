package com.onlineshopping.cart.entity;

import java.time.Instant;
import java.util.UUID;

public record CartItem(UUID userId, UUID productId, long quantity, UUID itemId, UUID revision,
        long additionsTotal, long editVersion, Instant createdAt, Instant updatedAt) {
}
