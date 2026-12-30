package com.onlineshopping.order.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.order.dto.CartClearRequest;
import com.onlineshopping.order.dto.CartResponse;
import com.onlineshopping.order.dto.OrderLineResponse;
import com.onlineshopping.order.dto.OrderResponse;
import com.onlineshopping.order.dto.PaymentResultRequest;
import com.onlineshopping.order.dto.PaymentResultResponse;
import com.onlineshopping.order.dto.ProductResponse;
import com.onlineshopping.order.dto.ReservationRequest;
import com.onlineshopping.order.dto.ReservationResponse;
import com.onlineshopping.order.entity.OrderLine;
import com.onlineshopping.order.entity.OrderRecord;
import com.onlineshopping.order.entity.OrderStatus;
import com.onlineshopping.order.entity.PaymentOutcome;
import com.onlineshopping.order.entity.ReservationState;
import com.onlineshopping.order.repository.OrderRepository;
import com.onlineshopping.order.repository.OrderRepository.PaymentEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OrderService {
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final int MAX_ORDER_ITEMS = 100;
    private static final int RECOVERY_BATCH_SIZE = 50;

    private final OrderRepository orders;
    private final CartServiceClient carts;
    private final ProductServiceClient products;
    private final InventoryServiceClient inventory;
    private final TransactionTemplate transactions;

    public OrderService(OrderRepository orders, CartServiceClient carts, ProductServiceClient products,
            InventoryServiceClient inventory, PlatformTransactionManager transactionManager) {
        this.orders = orders;
        this.carts = carts;
        this.products = products;
        this.inventory = inventory;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public OrderResponse checkout(UUID userId, String accessToken, String idempotencyKey) {
        String key = validateIdempotencyKey(idempotencyKey);
        Optional<OrderRecord> existing = orders.findByUserAndKey(userId, key).map(orders::withItems);
        OrderRecord order;
        if (existing.isPresent()) {
            order = existing.get();
        } else {
            List<OrderLine> snapshot = createSnapshot(accessToken);
            BigDecimal total = snapshot.stream().map(OrderLine::lineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
            UUID id = UUID.randomUUID();
            Boolean inserted = transactions.execute(status ->
                    orders.insertIfAbsent(id, userId, key, total, snapshot));
            order = orders.findByUserAndKey(userId, key).map(orders::withItems)
                    .orElseThrow(() -> new IllegalStateException("Persisted order could not be loaded"));
            if (Boolean.TRUE.equals(inserted) && !id.equals(order.id())) {
                throw new IllegalStateException("Idempotency key resolved to a different order");
            }
        }

        order = reconcile(order.id());
        if (order.status() == OrderStatus.CANCELLED || order.status() == OrderStatus.EXPIRED
                || order.reservationState() == ReservationState.FAILED) {
            throw conflict("Checkout could not reserve stock; start a new checkout with a new Idempotency-Key");
        }
        if (order.reservationState() != ReservationState.RESERVED
                && order.reservationState() != ReservationState.CONFIRMED) {
            throw unavailable("Checkout reservation is still being recovered; retry with the same Idempotency-Key");
        }
        return response(order);
    }

    public List<OrderResponse> getOrders(UUID userId) {
        return orders.findByUser(userId).stream().map(OrderService::response).toList();
    }

    public OrderResponse getOrder(UUID userId, UUID orderId) {
        return orders.findByUserAndId(userId, orderId).map(orders::withItems)
                .map(OrderService::response)
                .orElseThrow(() -> notFound("Order not found"));
    }

    public PaymentResultResponse paymentResult(UUID orderId, PaymentResultRequest request) {
        PaymentEvent event = transactions.execute(status -> preparePaymentEvent(orderId, request));
        if (event == null) {
            throw new IllegalStateException("Payment event could not be persisted");
        }
        if ("PENDING".equals(event.result())) {
            reconcile(orderId);
            event = orders.findPaymentEvent(request.eventId())
                    .orElseThrow(() -> new IllegalStateException("Persisted payment event could not be loaded"));
        }
        OrderRecord order = orders.lockById(orderId)
                .map(orders::withItems)
                .orElseThrow(() -> notFound("Order not found"));
        return new PaymentResultResponse(orderId, order.status(), event.result(), order.refundRequired());
    }

    public void recoverPendingOrders() {
        for (UUID id : orders.findRecoverableIds(RECOVERY_BATCH_SIZE)) {
            try {
                reconcile(id);
            } catch (RuntimeException exception) {
                log.warn("Order recovery deferred: orderId={}, exceptionType={}",
                        id, exception.getClass().getSimpleName());
            }
        }
    }

    private List<OrderLine> createSnapshot(String accessToken) {
        CartResponse cart = carts.getCart(accessToken);
        if (cart.items().isEmpty()) {
            throw conflict("Cannot checkout an empty cart");
        }
        if (cart.items().size() > MAX_ORDER_ITEMS) {
            throw conflict("A checkout may contain at most 100 products");
        }
        List<OrderLine> items = new ArrayList<>();
        for (CartResponse.CartLine cartLine : cart.items()) {
            ProductResponse product = products.getProduct(cartLine.productId(), accessToken);
            if (!product.active()) {
                throw conflict("Inactive products cannot be checked out");
            }
            if (product.name().length() > 300) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "Product catalog returned a product name that is too long");
            }
            items.add(new OrderLine(product.id(), product.name(), cartLine.quantity(), product.price(),
                    cartLine.itemId(), cartLine.revision(), cartLine.additionsTotal(), cartLine.editVersion()));
        }
        items.sort(Comparator.comparing(OrderLine::productId));
        return List.copyOf(items);
    }

    private PaymentEvent preparePaymentEvent(UUID orderId, PaymentResultRequest request) {
        OrderRecord order = orders.lockById(orderId)
                .orElseThrow(() -> notFound("Order not found"));
        boolean inserted = orders.insertPaymentEvent(request.eventId(), orderId, request.outcome());
        PaymentEvent event = orders.findPaymentEvent(request.eventId())
                .orElseThrow(() -> new IllegalStateException("Payment event was not persisted"));
        if (!event.orderId().equals(orderId) || event.outcome() != request.outcome()) {
            throw conflict("Payment event ID was already used with different data");
        }
        if (!inserted) {
            return event;
        }

        if (order.status() == OrderStatus.CONFIRMED) {
            orders.setPaymentEventResult(request.eventId(),
                    request.outcome() == PaymentOutcome.SUCCESS ? "CONFIRMED" : "ALREADY_CONFIRMED");
            return new PaymentEvent(request.eventId(), orderId, request.outcome(),
                    request.outcome() == PaymentOutcome.SUCCESS ? "CONFIRMED" : "ALREADY_CONFIRMED");
        }
        if (request.outcome() == PaymentOutcome.SUCCESS
                && (order.status() == OrderStatus.CANCELLED || order.status() == OrderStatus.EXPIRED
                        || order.paymentOutcome() == PaymentOutcome.FAILURE)) {
            orders.setRefundRequired(orderId);
            orders.setPaymentEventResult(request.eventId(), "REFUND_REQUIRED");
            return new PaymentEvent(request.eventId(), orderId, request.outcome(), "REFUND_REQUIRED");
        }
        orders.setPaymentOutcome(orderId, request.outcome());
        return event;
    }

    private OrderRecord reconcile(UUID orderId) {
        return transactions.execute(status -> {
            OrderRecord order = orders.lockById(orderId)
                    .map(orders::withItems)
                    .orElseThrow(() -> notFound("Order not found"));
            if (order.status() == OrderStatus.CONFIRMED) {
                clearCartIfNeeded(order);
                resolvePaymentEvents(orderId, OrderStatus.CONFIRMED);
                return loadOrder(orderId);
            }
            if (order.status() == OrderStatus.CANCELLED || order.status() == OrderStatus.EXPIRED) {
                releaseIfNeeded(order);
                resolvePaymentEvents(orderId, order.status());
                return loadOrder(orderId);
            }

            if (order.paymentOutcome() == PaymentOutcome.FAILURE) {
                releaseIfNeeded(order);
                orders.cancel(orderId);
                resolvePaymentEvents(orderId, OrderStatus.CANCELLED);
                return loadOrder(orderId);
            }

            if (order.reservationState() == ReservationState.PENDING
                    || (order.reservationState() == ReservationState.RESERVED
                            && order.paymentOutcome() == null
                            && order.reservationExpiresAt() != null
                            && !order.reservationExpiresAt().isAfter(Instant.now()))) {
                ReservationResponse reservation;
                try {
                    reservation = inventory.reserve(reservationRequest(order));
                } catch (ResponseStatusException exception) {
                    if (!isPermanentReservationRejection(exception)) {
                        throw exception;
                    }
                    orders.setReservation(orderId, ReservationState.FAILED, null);
                    orders.cancel(orderId);
                    resolvePaymentEvents(orderId, OrderStatus.CANCELLED);
                    return loadOrder(orderId);
                }
                switch (reservation.status()) {
                    case "RESERVED" -> {
                        orders.setReservation(orderId, ReservationState.RESERVED, reservation.expiresAt());
                        order = loadOrder(orderId);
                    }
                    case "EXPIRED" -> {
                        orders.expire(orderId, order.paymentOutcome() == PaymentOutcome.SUCCESS);
                        resolvePaymentEvents(orderId, OrderStatus.EXPIRED);
                        return loadOrder(orderId);
                    }
                    case "CONFIRMED" -> {
                        orders.setReservation(orderId, ReservationState.CONFIRMED, reservation.expiresAt());
                        order = loadOrder(orderId);
                    }
                    case "RELEASED" -> {
                        orders.setReservation(orderId, ReservationState.RELEASED, reservation.expiresAt());
                        orders.expire(orderId, order.paymentOutcome() == PaymentOutcome.SUCCESS);
                        resolvePaymentEvents(orderId, OrderStatus.EXPIRED);
                        return loadOrder(orderId);
                    }
                    default -> throw unavailable("Inventory reservation is not ready");
                }
            }

            if (order.paymentOutcome() == PaymentOutcome.SUCCESS) {
                if (order.reservationState() == ReservationState.CONFIRMED) {
                    orders.confirm(orderId);
                    order = loadOrder(orderId);
                    clearCartIfNeeded(order);
                    resolvePaymentEvents(orderId, OrderStatus.CONFIRMED);
                    return loadOrder(orderId);
                }
                if (order.reservationState() != ReservationState.RESERVED) {
                    orders.expire(orderId, true);
                    resolvePaymentEvents(orderId, OrderStatus.EXPIRED);
                    return loadOrder(orderId);
                }
                ReservationResponse reservation = inventory.confirm(orderId);
                if ("CONFIRMED".equals(reservation.status())) {
                    orders.confirm(orderId);
                    order = loadOrder(orderId);
                    clearCartIfNeeded(order);
                    resolvePaymentEvents(orderId, OrderStatus.CONFIRMED);
                    return loadOrder(orderId);
                }
                if ("EXPIRED".equals(reservation.status()) || "RELEASED".equals(reservation.status())) {
                    orders.expire(orderId, true);
                    resolvePaymentEvents(orderId, OrderStatus.EXPIRED);
                    return loadOrder(orderId);
                }
                throw unavailable("Inventory has not confirmed the reservation");
            }

            return loadOrder(orderId);
        });
    }

    private void releaseIfNeeded(OrderRecord order) {
        if (order.reservationState() == ReservationState.RESERVED) {
            ReservationResponse response = inventory.release(order.id());
            if (!"RELEASED".equals(response.status()) && !"EXPIRED".equals(response.status())) {
                throw unavailable("Inventory has not released the reservation");
            }
            orders.setReservation(order.id(),
                    "EXPIRED".equals(response.status()) ? ReservationState.EXPIRED : ReservationState.RELEASED,
                    response.expiresAt());
        } else if (order.reservationState() == ReservationState.PENDING) {
            try {
                ReservationResponse reservation = inventory.reserve(reservationRequest(order));
                if ("RESERVED".equals(reservation.status())) {
                    orders.setReservation(order.id(), ReservationState.RESERVED, reservation.expiresAt());
                    ReservationResponse released = inventory.release(order.id());
                    if (!"RELEASED".equals(released.status()) && !"EXPIRED".equals(released.status())) {
                        throw unavailable("Inventory has not released the reservation");
                    }
                    orders.setReservation(order.id(),
                            "EXPIRED".equals(released.status()) ? ReservationState.EXPIRED : ReservationState.RELEASED,
                            released.expiresAt());
                } else if ("EXPIRED".equals(reservation.status()) || "RELEASED".equals(reservation.status())) {
                    orders.setReservation(order.id(),
                            "EXPIRED".equals(reservation.status()) ? ReservationState.EXPIRED : ReservationState.RELEASED,
                            reservation.expiresAt());
                } else {
                    throw unavailable("Inventory has not resolved the reservation");
                }
            } catch (ResponseStatusException exception) {
                if (!isPermanentReservationRejection(exception)) {
                    throw exception;
                }
                orders.setReservation(order.id(), ReservationState.FAILED, null);
            }
        }
    }

    private void clearCartIfNeeded(OrderRecord order) {
        if (order.cartClearPending()) {
            CartClearRequest request = new CartClearRequest(order.id(), order.items().stream()
                    .map(item -> new CartClearRequest.Item(item.productId(), item.quantity(), item.cartItemId(),
                            item.cartRevision(), item.cartAdditionsTotal(), item.cartEditVersion()))
                    .toList());
            carts.clearUnchangedItems(order.userId(), request);
            orders.markCartCleared(order.id());
        }
    }

    private void resolvePaymentEvents(UUID orderId, OrderStatus status) {
        for (PaymentEvent event : orders.findPendingPaymentEvents(orderId)) {
            String result;
            if (status == OrderStatus.CONFIRMED) {
                result = event.outcome() == PaymentOutcome.SUCCESS ? "CONFIRMED" : "ALREADY_CONFIRMED";
            } else if (status == OrderStatus.CANCELLED && event.outcome() == PaymentOutcome.FAILURE) {
                result = "CANCELLED";
            } else if ((status == OrderStatus.CANCELLED || status == OrderStatus.EXPIRED)
                    && event.outcome() == PaymentOutcome.SUCCESS) {
                result = "REFUND_REQUIRED";
                orders.setRefundRequired(orderId);
            } else {
                result = "CANCELLED";
            }
            orders.setPaymentEventResult(event.eventId(), result);
        }
    }

    private OrderRecord loadOrder(UUID id) {
        return orders.lockById(id).map(orders::withItems)
                .orElseThrow(() -> new IllegalStateException("Order disappeared during processing"));
    }

    private static ReservationRequest reservationRequest(OrderRecord order) {
        return new ReservationRequest(order.id(), order.items().stream()
                .map(item -> new ReservationRequest.ReservationLine(item.productId(), item.quantity()))
                .toList());
    }

    private static OrderResponse response(OrderRecord order) {
        return new OrderResponse(order.id(), order.status(), order.total(), order.reservationExpiresAt(),
                order.createdAt(), order.updatedAt(), order.items().stream()
                        .map(item -> new OrderLineResponse(item.productId(), item.productName(), item.quantity(),
                                item.unitPrice(), item.lineTotal()))
                        .toList());
    }

    private static String validateIdempotencyKey(String key) {
        if (key == null || key.isBlank() || key.length() > 200 || !key.equals(key.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Idempotency-Key must contain 1 to 200 non-whitespace characters");
        }
        return key;
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    private static ResponseStatusException unavailable(String message) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, message);
    }

    private static boolean isPermanentReservationRejection(ResponseStatusException exception) {
        int status = exception.getStatusCode().value();
        return status == HttpStatus.BAD_REQUEST.value() || status == HttpStatus.CONFLICT.value();
    }
}
