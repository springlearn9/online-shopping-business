package com.onlineshopping.payment.dto;

import java.util.UUID;

import com.onlineshopping.payment.entity.PaymentOutcome;

public record PaymentResultRequest(UUID eventId, PaymentOutcome outcome) {
}
