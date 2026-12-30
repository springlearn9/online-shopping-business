package com.onlineshopping.inventory.entity;

import java.time.Instant;
import java.util.UUID;

public record StockItem(UUID productId, long availableQuantity, long reservedQuantity, Instant updatedAt) {
    public StockItem withAvailable(long quantity) {
        return new StockItem(productId, quantity, reservedQuantity, Instant.now());
    }

    public StockItem reserve(long quantity) {
        return new StockItem(productId, Math.subtractExact(availableQuantity, quantity),
                Math.addExact(reservedQuantity, quantity), Instant.now());
    }

    public StockItem confirm(long quantity) {
        return new StockItem(productId, availableQuantity, Math.subtractExact(reservedQuantity, quantity),
                Instant.now());
    }

    public StockItem release(long quantity) {
        return new StockItem(productId, Math.addExact(availableQuantity, quantity),
                Math.subtractExact(reservedQuantity, quantity), Instant.now());
    }
}
