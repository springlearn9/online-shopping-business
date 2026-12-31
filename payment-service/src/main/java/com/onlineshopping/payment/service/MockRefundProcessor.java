package com.onlineshopping.payment.service;

import java.util.UUID;

import com.onlineshopping.payment.repository.PaymentRepository;
import org.springframework.stereotype.Component;

@Component
public class MockRefundProcessor {
    private final PaymentRepository payments;

    public MockRefundProcessor(PaymentRepository payments) {
        this.payments = payments;
    }

    public void refund(UUID paymentId) {
        payments.recordRefundOnce(paymentId);
    }
}
