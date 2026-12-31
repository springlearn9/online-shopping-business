package com.onlineshopping.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.payment.dto.OrderSnapshot;
import com.onlineshopping.payment.entity.PaymentOutcome;
import com.onlineshopping.payment.entity.PaymentRecord;
import com.onlineshopping.payment.repository.PaymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID ORDER_ID = UUID.randomUUID();
    private static final String KEY = "pay-order-once";
    private static final BigDecimal AMOUNT = new BigDecimal("14.50");

    @Mock
    private PaymentRepository payments;
    @Mock
    private OrderServiceClient orders;
    @Mock
    private MockPaymentProcessor processor;
    @Mock
    private PaymentCallbackWorker callbacks;

    private PaymentService service;

    @BeforeEach
    void setUp() {
        service = new PaymentService(payments, orders, processor, callbacks);
    }

    @Test
    void savesOnlyTheOrderServiceTotalAndReportsTheMockOutcome() {
        when(orders.getOrder(ORDER_ID, "user-token"))
                .thenReturn(new OrderSnapshot(ORDER_ID, "PENDING_PAYMENT", AMOUNT));
        when(payments.findByOrderId(ORDER_ID)).thenReturn(Optional.empty());
        when(payments.findByUserAndIdempotencyKey(USER_ID, KEY)).thenReturn(Optional.empty());
        when(processor.charge(AMOUNT)).thenReturn(PaymentOutcome.FAILURE);
        when(payments.insert(org.mockito.ArgumentMatchers.any())).thenReturn(true);

        var response = service.pay(USER_ID, ORDER_ID, KEY, "user-token");

        assertThat(response.amount()).isEqualTo(AMOUNT);
        assertThat(response.outcome()).isEqualTo(PaymentOutcome.FAILURE);
        verify(payments).insert(org.mockito.ArgumentMatchers.argThat(payment ->
                payment.amount().equals(AMOUNT) && payment.outcome() == PaymentOutcome.FAILURE));
        verify(callbacks).attempt(org.mockito.ArgumentMatchers.any(UUID.class));
    }

    @Test
    void replaysTheSamePaymentWithoutChargingAgain() {
        PaymentRecord existing = payment(ORDER_ID, KEY);
        when(orders.getOrder(ORDER_ID, "user-token"))
                .thenReturn(new OrderSnapshot(ORDER_ID, "CONFIRMED", AMOUNT));
        when(payments.findByOrderId(ORDER_ID)).thenReturn(Optional.of(existing));
        when(payments.findByUserAndIdempotencyKey(USER_ID, KEY)).thenReturn(Optional.of(existing));
        when(payments.findById(existing.id())).thenReturn(Optional.of(existing));

        var response = service.pay(USER_ID, ORDER_ID, KEY, "user-token");

        assertThat(response.id()).isEqualTo(existing.id());
        verify(processor, never()).charge(org.mockito.ArgumentMatchers.any());
        verify(payments, never()).insert(org.mockito.ArgumentMatchers.any());
        verify(callbacks).attempt(existing.id());
    }

    @Test
    void rejectsNonPendingOrderBeforeCreatingPayment() {
        when(orders.getOrder(ORDER_ID, "user-token"))
                .thenReturn(new OrderSnapshot(ORDER_ID, "CANCELLED", AMOUNT));
        when(payments.findByOrderId(ORDER_ID)).thenReturn(Optional.empty());
        when(payments.findByUserAndIdempotencyKey(USER_ID, KEY)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.pay(USER_ID, ORDER_ID, KEY, "user-token"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Only pending-payment");
        verify(processor, never()).charge(org.mockito.ArgumentMatchers.any());
        verify(payments, never()).insert(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void requiresAnIdempotencyKey() {
        assertThatThrownBy(() -> service.pay(USER_ID, ORDER_ID, " ", "user-token"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Idempotency-Key");
        verify(orders, never()).getOrder(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    private PaymentRecord payment(UUID orderId, String key) {
        return new PaymentRecord(UUID.randomUUID(), USER_ID, orderId, key, AMOUNT, PaymentOutcome.SUCCESS,
                false, false, false, Instant.now(), Instant.now());
    }
}
