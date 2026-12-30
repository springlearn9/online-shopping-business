package com.onlineshopping.order.dto;

import java.util.List;

public record CartResponse(List<CartLine> items) {
    public record CartLine(java.util.UUID productId, long quantity, java.util.UUID itemId, java.util.UUID revision,
            long additionsTotal, long editVersion) {
    }
}
