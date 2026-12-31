package com.onlineshopping.payment.repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.payment.entity.PaymentOutcome;
import com.onlineshopping.payment.entity.PaymentRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class PaymentRepository {
    private static final RowMapper<PaymentRecord> PAYMENT_ROW = (result, row) -> new PaymentRecord(
            result.getObject("id", UUID.class),
            result.getObject("user_id", UUID.class),
            result.getObject("order_id", UUID.class),
            result.getString("idempotency_key"),
            result.getBigDecimal("amount"),
            PaymentOutcome.valueOf(result.getString("outcome")),
            result.getBoolean("callback_pending"),
            result.getBoolean("refund_required"),
            result.getBoolean("refunded"),
            result.getTimestamp("created_at").toInstant(),
            result.getTimestamp("updated_at").toInstant());

    private final JdbcTemplate jdbc;

    public PaymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<PaymentRecord> findByOrderId(UUID orderId) {
        return findOne("SELECT * FROM payments WHERE order_id = ?", orderId);
    }

    public Optional<PaymentRecord> findByUserAndIdempotencyKey(UUID userId, String idempotencyKey) {
        return findOne("SELECT * FROM payments WHERE user_id = ? AND idempotency_key = ?",
                userId, idempotencyKey);
    }

    public Optional<PaymentRecord> findById(UUID paymentId) {
        return findOne("SELECT * FROM payments WHERE id = ?", paymentId);
    }

    public boolean insert(PaymentRecord payment) {
        return jdbc.update("""
                INSERT INTO payments (id, user_id, order_id, idempotency_key, amount, outcome,
                    callback_pending, refund_required, refunded, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, true, false, false, now(), now())
                ON CONFLICT DO NOTHING
                """, payment.id(), payment.userId(), payment.orderId(), payment.idempotencyKey(),
                payment.amount(), payment.outcome().name()) == 1;
    }

    public List<PaymentRecord> findPendingCallbacks(int limit) {
        return jdbc.query("""
                SELECT * FROM payments WHERE callback_pending = true
                ORDER BY updated_at, id LIMIT ?
                """, PAYMENT_ROW, limit);
    }

    public void deferCallback(UUID paymentId) {
        jdbc.update("""
                UPDATE payments SET updated_at = now()
                WHERE id = ? AND callback_pending = true
                """, paymentId);
    }

    @Transactional
    public void recordRefundOnce(UUID paymentId) {
        jdbc.update("""
                INSERT INTO payment_refunds (payment_id, amount, created_at)
                SELECT id, amount, now() FROM payments WHERE id = ?
                ON CONFLICT (payment_id) DO NOTHING
                """, paymentId);
    }

    @Transactional
    public void completeCallback(UUID paymentId, boolean refundRequired) {
        jdbc.update("""
                UPDATE payments
                SET callback_pending = false, refund_required = ?, refunded = ?, updated_at = now()
                WHERE id = ?
                """, refundRequired, refundRequired, paymentId);
    }

    private Optional<PaymentRecord> findOne(String sql, Object... args) {
        return jdbc.query(sql, PAYMENT_ROW, args).stream().findFirst();
    }
}
