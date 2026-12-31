package com.onlineshopping.payment.service;

import java.util.UUID;

import com.onlineshopping.payment.dto.PaymentResultResponse;
import com.onlineshopping.payment.entity.PaymentRecord;
import com.onlineshopping.payment.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class PaymentCallbackWorker {
    private static final Logger log = LoggerFactory.getLogger(PaymentCallbackWorker.class);
    private final PaymentRepository payments;
    private final OrderServiceClient orders;
    private final MockRefundProcessor refunds;

    public PaymentCallbackWorker(PaymentRepository payments, OrderServiceClient orders, MockRefundProcessor refunds) {
        this.payments = payments;
        this.orders = orders;
        this.refunds = refunds;
    }

    public void attempt(UUID paymentId) {
        PaymentRecord payment = payments.findById(paymentId).orElseThrow(
                () -> new IllegalStateException("Payment disappeared before callback"));
        if (!payment.callbackPending()) {
            return;
        }
        try {
            PaymentResultResponse result = orders.reportPayment(payment.orderId(), payment.id(), payment.outcome());
            if ("PENDING".equals(result.result())) {
                payments.deferCallback(payment.id());
                return;
            }
            boolean refundRequired = result.refundRequired() || "REFUND_REQUIRED".equals(result.result());
            if (refundRequired) {
                refunds.refund(payment.id());
            }
            payments.completeCallback(payment.id(), refundRequired);
        } catch (RuntimeException exception) {
            log.warn("Payment callback deferred: paymentId={}, exceptionType={}",
                    payment.id(), exception.getClass().getSimpleName());
            payments.deferCallback(payment.id());
        }
    }

    public void retryPending() {
        for (PaymentRecord payment : payments.findPendingCallbacks(100)) {
            attempt(payment.id());
        }
    }
}
