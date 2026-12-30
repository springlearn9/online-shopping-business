package com.onlineshopping.cart.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record CheckoutCartItemRequest(
        @NotNull UUID productId,
        @Positive long quantity,
        @NotNull UUID itemId,
        @NotNull UUID revision,
        @jakarta.validation.constraints.PositiveOrZero long additionsTotal,
        @jakarta.validation.constraints.PositiveOrZero long editVersion) {
}
