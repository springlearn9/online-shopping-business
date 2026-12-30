package com.onlineshopping.inventory.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.inventory.entity.Reservation;
import com.onlineshopping.inventory.entity.ReservationStatus;
import com.onlineshopping.inventory.entity.StockItem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class InventoryRepository {
    private static final RowMapper<StockItem> STOCK_ROW = (result, row) -> new StockItem(
            result.getObject("product_id", UUID.class),
            result.getLong("available_quantity"),
            result.getLong("reserved_quantity"),
            result.getTimestamp("updated_at").toInstant());

    private static final RowMapper<Reservation> RESERVATION_ROW = (result, row) -> new Reservation(
            result.getObject("order_id", UUID.class),
            ReservationStatus.valueOf(result.getString("status")),
            result.getTimestamp("expires_at").toInstant(),
            result.getTimestamp("created_at").toInstant(),
            result.getTimestamp("updated_at").toInstant());

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;

    public InventoryRepository(JdbcTemplate jdbc, NamedParameterJdbcTemplate namedJdbc) {
        this.jdbc = jdbc;
        this.namedJdbc = namedJdbc;
    }

    public boolean createStockIfAbsent(UUID productId, long quantity, Instant now) {
        return jdbc.update("""
                INSERT INTO stock_items (product_id, available_quantity, reserved_quantity, updated_at)
                VALUES (?, ?, 0, ?)
                ON CONFLICT (product_id) DO NOTHING
                """, productId, quantity, Timestamp.from(now)) == 1;
    }

    public Optional<StockItem> findStock(UUID productId) {
        return jdbc.query("SELECT * FROM stock_items WHERE product_id = ?", STOCK_ROW, productId)
                .stream().findFirst();
    }

    public Optional<StockItem> lockStock(UUID productId) {
        return jdbc.query("SELECT * FROM stock_items WHERE product_id = ? FOR UPDATE", STOCK_ROW, productId)
                .stream().findFirst();
    }

    public List<StockItem> lockStocks(Collection<UUID> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }
        return namedJdbc.query("""
                SELECT * FROM stock_items
                WHERE product_id IN (:productIds)
                ORDER BY product_id
                FOR UPDATE
                """, new MapSqlParameterSource("productIds", productIds), STOCK_ROW);
    }

    public void updateStock(StockItem stock) {
        jdbc.update("""
                UPDATE stock_items
                SET available_quantity = ?, reserved_quantity = ?, updated_at = ?
                WHERE product_id = ?
                """, stock.availableQuantity(), stock.reservedQuantity(), Timestamp.from(stock.updatedAt()),
                stock.productId());
    }

    public void createReservationIfAbsent(UUID orderId, Instant now) {
        jdbc.update("""
                INSERT INTO reservations (order_id, status, expires_at, created_at, updated_at)
                VALUES (?, 'PENDING', ?, ?, ?)
                ON CONFLICT (order_id) DO NOTHING
                """, orderId, Timestamp.from(now), Timestamp.from(now), Timestamp.from(now));
    }

    public Optional<Reservation> lockReservation(UUID orderId) {
        return jdbc.query("SELECT * FROM reservations WHERE order_id = ? FOR UPDATE", RESERVATION_ROW, orderId)
                .stream().findFirst();
    }

    public List<Reservation> lockExpiredReservations(Instant now, int limit) {
        return jdbc.query("""
                SELECT * FROM reservations
                WHERE status = 'RESERVED' AND expires_at <= ?
                ORDER BY expires_at, order_id
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """, RESERVATION_ROW, Timestamp.from(now), limit);
    }

    public Map<UUID, Long> findReservationItems(UUID orderId) {
        return jdbc.query("""
                SELECT product_id, quantity
                FROM reservation_items
                WHERE order_id = ?
                ORDER BY product_id
                """, result -> {
            Map<UUID, Long> items = new LinkedHashMap<>();
            while (result.next()) {
                items.put(result.getObject("product_id", UUID.class), result.getLong("quantity"));
            }
            return items;
        }, orderId);
    }

    public void insertReservationItems(UUID orderId, Map<UUID, Long> items) {
        List<Object[]> rows = new ArrayList<>();
        items.forEach((productId, quantity) -> rows.add(new Object[] { orderId, productId, quantity }));
        jdbc.batchUpdate("""
                INSERT INTO reservation_items (order_id, product_id, quantity)
                VALUES (?, ?, ?)
                """, rows);
    }

    public void updateReservation(UUID orderId, ReservationStatus status, Instant expiresAt, Instant updatedAt) {
        jdbc.update("""
                UPDATE reservations
                SET status = ?, expires_at = ?, updated_at = ?
                WHERE order_id = ?
                """, status.name(), Timestamp.from(expiresAt), Timestamp.from(updatedAt), orderId);
    }
}
