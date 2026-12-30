package com.onlineshopping.order.dto;

import java.util.UUID;

import com.onlineshopping.order.entity.OrderStatus;

public record PaymentResultResponse(UUID orderId, OrderStatus status, String result, boolean refundRequired) {
}
