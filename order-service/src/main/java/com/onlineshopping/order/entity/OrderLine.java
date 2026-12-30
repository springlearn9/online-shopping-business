package com.onlineshopping.order.entity;

import java.math.BigDecimal;
import java.util.UUID;

public record OrderLine(UUID productId, String productName, long quantity, BigDecimal unitPrice, UUID cartItemId,
        UUID cartRevision, long cartAdditionsTotal, long cartEditVersion) {
    public BigDecimal lineTotal() {
        return unitPrice.multiply(BigDecimal.valueOf(quantity));
    }
}
