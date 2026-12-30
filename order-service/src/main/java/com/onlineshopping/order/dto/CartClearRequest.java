package com.onlineshopping.order.dto;

import java.util.List;
import java.util.UUID;

public record CartClearRequest(UUID orderId, List<Item> items) {
    public record Item(UUID productId, long quantity, UUID itemId, UUID revision,
            long additionsTotal, long editVersion) {
    }
}
