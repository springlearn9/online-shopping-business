package com.onlineshopping.order.controller;

import java.util.UUID;

import com.onlineshopping.order.dto.PaymentResultRequest;
import com.onlineshopping.order.dto.PaymentResultResponse;
import com.onlineshopping.order.service.OrderService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequestMapping("/internal/orders")
public class InternalPaymentController {
    private final OrderService orders;

    public InternalPaymentController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping("/{orderId}/payment-result")
    public PaymentResultResponse paymentResult(@PathVariable UUID orderId,
            @Valid @RequestBody PaymentResultRequest request) {
        return orders.paymentResult(orderId, request);
    }
}
