package com.onlineshopping.payment.dto;

import java.util.UUID;

public record PaymentResultResponse(UUID orderId, String status, String result, boolean refundRequired) {
}
