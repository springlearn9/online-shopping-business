package com.onlineshopping.order.repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.order.entity.OrderLine;
import com.onlineshopping.order.entity.OrderRecord;
import com.onlineshopping.order.entity.OrderStatus;
import com.onlineshopping.order.entity.PaymentOutcome;
import com.onlineshopping.order.entity.ReservationState;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {
    private static final RowMapper<OrderRecord> ORDER_ROW = (result, row) -> new OrderRecord(
            result.getObject("id", UUID.class),
            result.getObject("user_id", UUID.class),
            result.getString("idempotency_key"),
            OrderStatus.valueOf(result.getString("status")),
            ReservationState.valueOf(result.getString("reservation_state")),
            result.getString("payment_outcome") == null ? null
                    : PaymentOutcome.valueOf(result.getString("payment_outcome")),
            result.getBoolean("refund_required"),
            result.getBoolean("cart_clear_pending"),
            result.getTimestamp("reservation_expires_at") == null ? null
                    : result.getTimestamp("reservation_expires_at").toInstant(),
            result.getBigDecimal("total"),
            result.getTimestamp("created_at").toInstant(),
            result.getTimestamp("updated_at").toInstant(),
            List.of());

    private static final RowMapper<OrderLine> LINE_ROW = (result, row) -> new OrderLine(
            result.getObject("product_id", UUID.class),
            result.getString("product_name"),
            result.getLong("quantity"),
            result.getBigDecimal("unit_price"),
            result.getObject("cart_item_id", UUID.class),
            result.getObject("cart_revision", UUID.class),
            result.getLong("cart_additions_total"),
            result.getLong("cart_edit_version"));

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;

    public OrderRepository(JdbcTemplate jdbc, NamedParameterJdbcTemplate namedJdbc) {
        this.jdbc = jdbc;
        this.namedJdbc = namedJdbc;
    }

    public boolean insertIfAbsent(UUID id, UUID userId, String idempotencyKey, BigDecimal total,
            List<OrderLine> items) {
        List<UUID> inserted = jdbc.query("""
                INSERT INTO orders (id, user_id, idempotency_key, status, reservation_state, total,
                    refund_required, cart_clear_pending, created_at, updated_at)
                VALUES (?, ?, ?, 'PENDING_PAYMENT', 'PENDING', ?, false, false, now(), now())
                ON CONFLICT (user_id, idempotency_key) DO NOTHING
                RETURNING id
                """, (result, row) -> result.getObject("id", UUID.class), id, userId, idempotencyKey, total);
        if (inserted.isEmpty()) {
            return false;
        }
        List<Object[]> rows = new ArrayList<>();
        for (OrderLine item : items) {
            rows.add(new Object[] { id, item.productId(), item.productName(), item.quantity(), item.unitPrice(),
                    item.cartItemId(), item.cartRevision(), item.cartAdditionsTotal(), item.cartEditVersion() });
        }
        jdbc.batchUpdate("""
                INSERT INTO order_items (order_id, product_id, product_name, quantity, unit_price, cart_item_id,
                    cart_revision, cart_additions_total, cart_edit_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, rows);
        return true;
    }

    public Optional<OrderRecord> findByUserAndKey(UUID userId, String key) {
        return findOne("SELECT * FROM orders WHERE user_id = ? AND idempotency_key = ?", userId, key);
    }

    public Optional<OrderRecord> findByUserAndId(UUID userId, UUID id) {
        return findOne("SELECT * FROM orders WHERE user_id = ? AND id = ?", userId, id);
    }

    public Optional<OrderRecord> lockById(UUID id) {
        return findOne("SELECT * FROM orders WHERE id = ? FOR UPDATE", id);
    }

    public List<OrderRecord> findByUser(UUID userId) {
        List<OrderRecord> orders = jdbc.query("""
                SELECT * FROM orders WHERE user_id = ? ORDER BY created_at DESC, id
                """, ORDER_ROW, userId);
        return withItems(orders);
    }

    public List<UUID> findRecoverableIds(int limit) {
        return jdbc.query("""
                SELECT id FROM orders
                WHERE status = 'PENDING_PAYMENT'
                   OR (status = 'CONFIRMED' AND cart_clear_pending = true)
                ORDER BY updated_at, id
                LIMIT ?
                """, (result, row) -> result.getObject("id", UUID.class), limit);
    }

    public List<OrderLine> findItems(UUID orderId) {
        return jdbc.query("""
                SELECT * FROM order_items WHERE order_id = ? ORDER BY product_id
                """, LINE_ROW, orderId);
    }

    public OrderRecord withItems(OrderRecord order) {
        return order == null ? null : copyWithItems(order, findItems(order.id()));
    }

    public List<OrderRecord> withItems(List<OrderRecord> orders) {
        return orders.stream().map(this::withItems).toList();
    }

    public void setPaymentOutcome(UUID orderId, PaymentOutcome outcome) {
        jdbc.update("""
                UPDATE orders SET payment_outcome = ?, updated_at = now()
                WHERE id = ? AND payment_outcome IS NULL
                """, outcome.name(), orderId);
    }

    public void setReservation(UUID orderId, ReservationState state, java.time.Instant expiresAt) {
        jdbc.update("""
                UPDATE orders
                SET reservation_state = ?, reservation_expires_at = ?, updated_at = now()
                WHERE id = ?
                """, state.name(), expiresAt == null ? null : Timestamp.from(expiresAt), orderId);
    }

    public void setStatus(UUID orderId, OrderStatus status) {
        jdbc.update("UPDATE orders SET status = ?, updated_at = now() WHERE id = ?",
                status.name(), orderId);
    }

    public void cancel(UUID orderId) {
        jdbc.update("""
                UPDATE orders SET status = 'CANCELLED', updated_at = now()
                WHERE id = ? AND status = 'PENDING_PAYMENT'
                """, orderId);
    }

    public void expire(UUID orderId, boolean refundRequired) {
        jdbc.update("""
                UPDATE orders
                SET status = 'EXPIRED', reservation_state = 'EXPIRED',
                    refund_required = refund_required OR ?, updated_at = now()
                WHERE id = ? AND status = 'PENDING_PAYMENT'
                """, refundRequired, orderId);
    }

    public void confirm(UUID orderId) {
        jdbc.update("""
                UPDATE orders
                SET status = 'CONFIRMED', reservation_state = 'CONFIRMED', cart_clear_pending = true,
                    updated_at = now()
                WHERE id = ? AND status = 'PENDING_PAYMENT' AND payment_outcome = 'SUCCESS'
                """, orderId);
    }

    public void setRefundRequired(UUID orderId) {
        jdbc.update("UPDATE orders SET refund_required = true, updated_at = now() WHERE id = ?", orderId);
    }

    public void markCartCleared(UUID orderId) {
        jdbc.update("""
                UPDATE orders SET cart_clear_pending = false, updated_at = now()
                WHERE id = ? AND status = 'CONFIRMED'
                """, orderId);
    }

    public boolean insertPaymentEvent(UUID eventId, UUID orderId, PaymentOutcome outcome) {
        return jdbc.update("""
                INSERT INTO order_payment_events (event_id, order_id, outcome, result, created_at, updated_at)
                VALUES (?, ?, ?, 'PENDING', now(), now())
                ON CONFLICT (event_id) DO NOTHING
                """, eventId, orderId, outcome.name()) == 1;
    }

    public Optional<PaymentEvent> findPaymentEvent(UUID eventId) {
        return jdbc.query("""
                SELECT event_id, order_id, outcome, result
                FROM order_payment_events WHERE event_id = ?
                """, (result, row) -> new PaymentEvent(
                result.getObject("event_id", UUID.class),
                result.getObject("order_id", UUID.class),
                PaymentOutcome.valueOf(result.getString("outcome")),
                result.getString("result")), eventId).stream().findFirst();
    }

    public void setPaymentEventResult(UUID eventId, String result) {
        jdbc.update("""
                UPDATE order_payment_events SET result = ?, updated_at = now() WHERE event_id = ?
                """, result, eventId);
    }

    public List<UUID> findPendingPaymentEventIds(UUID orderId) {
        return jdbc.query("""
                SELECT event_id FROM order_payment_events
                WHERE order_id = ? AND result = 'PENDING'
                """, (result, row) -> result.getObject("event_id", UUID.class), orderId);
    }

    public List<PaymentEvent> findPendingPaymentEvents(UUID orderId) {
        return jdbc.query("""
                SELECT event_id, order_id, outcome, result
                FROM order_payment_events WHERE order_id = ? AND result = 'PENDING'
                """, (result, row) -> new PaymentEvent(
                result.getObject("event_id", UUID.class),
                result.getObject("order_id", UUID.class),
                PaymentOutcome.valueOf(result.getString("outcome")),
                result.getString("result")), orderId);
    }

    private Optional<OrderRecord> findOne(String sql, Object... args) {
        return jdbc.query(sql, ORDER_ROW, args).stream().findFirst();
    }

    private static OrderRecord copyWithItems(OrderRecord order, List<OrderLine> items) {
        return new OrderRecord(order.id(), order.userId(), order.idempotencyKey(), order.status(),
                order.reservationState(), order.paymentOutcome(), order.refundRequired(), order.cartClearPending(),
                order.reservationExpiresAt(), order.total(), order.createdAt(), order.updatedAt(), items);
    }

    public record PaymentEvent(UUID eventId, UUID orderId, PaymentOutcome outcome, String result) {
    }
}
