package com.onlineshopping.payment.service;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.payment.dto.OrderSnapshot;
import com.onlineshopping.payment.dto.PaymentResponse;
import com.onlineshopping.payment.entity.PaymentOutcome;
import com.onlineshopping.payment.entity.PaymentRecord;
import com.onlineshopping.payment.repository.PaymentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PaymentService {
    private static final String PENDING_PAYMENT = "PENDING_PAYMENT";
    private final PaymentRepository payments;
    private final OrderServiceClient orders;
    private final MockPaymentProcessor processor;
    private final PaymentCallbackWorker callbacks;

    public PaymentService(PaymentRepository payments, OrderServiceClient orders,
            MockPaymentProcessor processor, PaymentCallbackWorker callbacks) {
        this.payments = payments;
        this.orders = orders;
        this.processor = processor;
        this.callbacks = callbacks;
    }

    public PaymentResponse pay(UUID userId, UUID orderId, String idempotencyKey, String accessToken) {
        validateIdempotencyKey(idempotencyKey);
        OrderSnapshot order = orders.getOrder(orderId, accessToken);
        if (!orderId.equals(order.id())) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Order service returned a different order");
        }

        Optional<PaymentRecord> byOrder = payments.findByOrderId(orderId);
        Optional<PaymentRecord> byKey = payments.findByUserAndIdempotencyKey(userId, idempotencyKey);
        PaymentRecord existing = existingPayment(byOrder, byKey, userId, orderId, idempotencyKey, order.total());
        if (existing != null) {
            callbacks.attempt(existing.id());
            return response(payments.findById(existing.id()).orElse(existing));
        }
        if (!PENDING_PAYMENT.equals(order.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only pending-payment orders can be paid");
        }

        PaymentRecord proposed = new PaymentRecord(UUID.randomUUID(), userId, orderId, idempotencyKey,
                order.total(), processor.charge(order.total()), true, false, false, null, null);
        if (!payments.insert(proposed)) {
            Optional<PaymentRecord> racedByOrder = payments.findByOrderId(orderId);
            Optional<PaymentRecord> racedByKey = payments.findByUserAndIdempotencyKey(userId, idempotencyKey);
            existing = existingPayment(racedByOrder, racedByKey, userId, orderId, idempotencyKey, order.total());
            if (existing == null) {
                throw new IllegalStateException("Conflicting payment could not be loaded");
            }
            callbacks.attempt(existing.id());
            return response(payments.findById(existing.id()).orElse(existing));
        }

        callbacks.attempt(proposed.id());
        return response(payments.findById(proposed.id()).orElse(proposed));
    }

    private static PaymentRecord existingPayment(Optional<PaymentRecord> byOrder, Optional<PaymentRecord> byKey,
            UUID userId, UUID orderId, String idempotencyKey, BigDecimal amount) {
        PaymentRecord existing = byOrder.orElseGet(() -> byKey.orElse(null));
        if (existing == null) {
            return null;
        }
        if (!existing.userId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        }
        if (!existing.orderId().equals(orderId) || !existing.idempotencyKey().equals(idempotencyKey)
                || !existing.amount().equals(amount)
                || byOrder.isPresent() && byKey.isPresent() && !byOrder.get().id().equals(byKey.get().id())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Idempotency-Key or order has already been used for a different payment");
        }
        return existing;
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || key.isBlank() || key.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Idempotency-Key is required and must contain 1 to 200 characters");
        }
    }

    private static PaymentResponse response(PaymentRecord payment) {
        return new PaymentResponse(payment.id(), payment.orderId(), payment.amount(), payment.outcome(),
                payment.callbackPending(), payment.refundRequired(), payment.refunded());
    }
}
