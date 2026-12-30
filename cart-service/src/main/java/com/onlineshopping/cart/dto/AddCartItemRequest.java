package com.onlineshopping.cart.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record AddCartItemRequest(@NotNull UUID productId, @NotNull @Positive Long quantity) {
}
