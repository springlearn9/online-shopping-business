package com.onlineshopping.order.dto;

import java.util.UUID;

import com.onlineshopping.order.entity.PaymentOutcome;
import jakarta.validation.constraints.NotNull;

public record PaymentResultRequest(@NotNull UUID eventId, @NotNull PaymentOutcome outcome) {
}
