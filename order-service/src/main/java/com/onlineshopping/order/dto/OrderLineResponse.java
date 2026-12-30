package com.onlineshopping.order.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record OrderLineResponse(
        UUID productId,
        String productName,
        long quantity,
        BigDecimal unitPrice,
        BigDecimal lineTotal) {
}
