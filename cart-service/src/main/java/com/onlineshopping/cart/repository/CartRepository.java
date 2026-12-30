package com.onlineshopping.cart.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.cart.entity.CartItem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class CartRepository {
    private static final RowMapper<CartItem> ROW_MAPPER = (result, row) -> new CartItem(
            result.getObject("user_id", UUID.class),
            result.getObject("product_id", UUID.class),
            result.getLong("quantity"),
            result.getObject("item_id", UUID.class),
            result.getObject("revision", UUID.class),
            result.getLong("additions_total"),
            result.getLong("edit_version"),
            result.getTimestamp("created_at").toInstant(),
            result.getTimestamp("updated_at").toInstant());

    private final JdbcTemplate jdbc;

    public CartRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<CartItem> findByUserId(UUID userId) {
        return jdbc.query("""
                SELECT * FROM cart_items
                WHERE user_id = ?
                ORDER BY created_at, product_id
                """, ROW_MAPPER, userId);
    }

    public Optional<CartItem> addWithinAvailability(UUID userId, UUID productId, long quantity,
            long availableQuantity, Instant now) {
        return jdbc.query("""
                INSERT INTO cart_items (user_id, product_id, quantity, created_at, updated_at, additions_total)
                SELECT ?, ?, ?, ?, ?, 0
                WHERE ? <= ?
                ON CONFLICT (user_id, product_id) DO UPDATE
                SET quantity = cart_items.quantity + EXCLUDED.quantity,
                    revision = gen_random_uuid(),
                    additions_total = cart_items.additions_total + EXCLUDED.quantity,
                    updated_at = EXCLUDED.updated_at
                WHERE cart_items.quantity + EXCLUDED.quantity <= ?
                RETURNING *
                """, ROW_MAPPER, userId, productId, quantity, Timestamp.from(now), Timestamp.from(now),
                quantity, availableQuantity, availableQuantity).stream().findFirst();
    }

    public Optional<CartItem> updateQuantity(UUID userId, UUID productId, long quantity, Instant now) {
        return jdbc.query("""
                UPDATE cart_items
                SET quantity = ?, revision = gen_random_uuid(), edit_version = edit_version + 1, updated_at = ?
                WHERE user_id = ? AND product_id = ?
                RETURNING *
                """, ROW_MAPPER, quantity, Timestamp.from(now), userId, productId).stream().findFirst();
    }

    public boolean remove(UUID userId, UUID productId) {
        return jdbc.update("DELETE FROM cart_items WHERE user_id = ? AND product_id = ?", userId, productId) == 1;
    }

    public void clear(UUID userId) {
        jdbc.update("DELETE FROM cart_items WHERE user_id = ?", userId);
    }

    public boolean claimCheckoutClear(UUID userId, UUID orderId) {
        int inserted = jdbc.update("""
                INSERT INTO cart_checkout_clears (order_id, user_id, created_at)
                VALUES (?, ?, now())
                ON CONFLICT (order_id) DO NOTHING
                """, orderId, userId);
        if (inserted == 1) {
            return true;
        }
        UUID existingUserId = jdbc.queryForObject(
                "SELECT user_id FROM cart_checkout_clears WHERE order_id = ?", UUID.class, orderId);
        if (!userId.equals(existingUserId)) {
            throw new IllegalStateException("Checkout clear order ID belongs to another user");
        }
        return false;
    }

    public void removePaidQuantity(UUID userId, CheckoutItem item) {
        int deleted = jdbc.update("""
                DELETE FROM cart_items
                WHERE user_id = ? AND product_id = ? AND item_id = ? AND quantity = ? AND revision = ?
                """, userId, item.productId(), item.itemId(), item.quantity(), item.revision());
        if (deleted == 0) {
            jdbc.update("""
                    UPDATE cart_items
                    SET quantity = quantity - ?, revision = gen_random_uuid(), updated_at = now()
                    WHERE user_id = ? AND product_id = ? AND item_id = ?
                        AND quantity >= ? AND additions_total > ? AND edit_version = ?
                    """, item.quantity(), userId, item.productId(), item.itemId(), item.quantity(),
                    item.additionsTotal(), item.editVersion());
        }
    }

    public record CheckoutItem(UUID productId, long quantity, UUID itemId, UUID revision,
            long additionsTotal, long editVersion) {
    }
}
