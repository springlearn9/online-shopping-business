package com.onlineshopping.payment.service;

import java.math.BigDecimal;

import com.onlineshopping.payment.entity.PaymentOutcome;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class MockPaymentProcessor {
    private final PaymentOutcome outcome;

    public MockPaymentProcessor(@Value("${app.mock-payment.outcome:SUCCESS}") String outcome) {
        this.outcome = PaymentOutcome.valueOf(outcome);
    }

    public PaymentOutcome charge(BigDecimal amount) {
        return outcome;
    }
}
