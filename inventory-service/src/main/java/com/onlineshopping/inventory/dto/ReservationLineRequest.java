package com.onlineshopping.inventory.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record ReservationLineRequest(@NotNull UUID productId, @NotNull @Positive Long quantity) {
}
