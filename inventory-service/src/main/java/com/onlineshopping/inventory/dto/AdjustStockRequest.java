package com.onlineshopping.inventory.dto;

import jakarta.validation.constraints.NotNull;

public record AdjustStockRequest(@NotNull Long delta) {
}
