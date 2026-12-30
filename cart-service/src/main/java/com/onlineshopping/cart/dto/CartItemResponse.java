package com.onlineshopping.cart.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record CartItemResponse(
        UUID productId,
        String productName,
        boolean active,
        long quantity,
        UUID itemId,
        UUID revision,
        long additionsTotal,
        long editVersion,
        BigDecimal unitPrice,
        BigDecimal lineTotal,
        Instant updatedAt) {
}
