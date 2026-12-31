package com.onlineshopping.payment.service;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.payment.dto.PaymentResultResponse;
import com.onlineshopping.payment.entity.PaymentOutcome;
import com.onlineshopping.payment.entity.PaymentRecord;
import com.onlineshopping.payment.repository.PaymentRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PaymentCallbackWorkerTest {
    @Mock
    private PaymentRepository payments;
    @Mock
    private OrderServiceClient orders;
    @Mock
    private MockRefundProcessor refunds;

    @Test
    void savesAnIdempotentRefundWhenOrderReportsRefundRequired() {
        PaymentRecord payment = payment();
        PaymentCallbackWorker worker = new PaymentCallbackWorker(payments, orders, refunds);
        when(payments.findById(payment.id())).thenReturn(Optional.of(payment));
        when(orders.reportPayment(payment.orderId(), payment.id(), payment.outcome()))
                .thenReturn(new PaymentResultResponse(payment.orderId(), "EXPIRED", "REFUND_REQUIRED", true));

        worker.attempt(payment.id());

        verify(refunds).refund(payment.id());
        verify(payments).completeCallback(payment.id(), true);
    }

    @Test
    void keepsCallbackPendingWhenOrderHasNotFinishedReconciling() {
        PaymentRecord payment = payment();
        PaymentCallbackWorker worker = new PaymentCallbackWorker(payments, orders, refunds);
        when(payments.findById(payment.id())).thenReturn(Optional.of(payment));
        when(orders.reportPayment(payment.orderId(), payment.id(), payment.outcome()))
                .thenReturn(new PaymentResultResponse(payment.orderId(), "PENDING_PAYMENT", "PENDING", false));

        worker.attempt(payment.id());

        verify(payments, never()).completeCallback(payment.id(), false);
        verify(payments).deferCallback(payment.id());
        verify(refunds, never()).refund(payment.id());
    }

    private static PaymentRecord payment() {
        Instant now = Instant.now();
        return new PaymentRecord(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "key",
                new BigDecimal("14.50"), PaymentOutcome.SUCCESS, true, false, false, now, now);
    }
}
