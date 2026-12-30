package com.onlineshopping.inventory.service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.onlineshopping.inventory.dto.AdjustStockRequest;
import com.onlineshopping.inventory.dto.ReservationResponse;
import com.onlineshopping.inventory.dto.ReserveRequest;
import com.onlineshopping.inventory.dto.SetStockRequest;
import com.onlineshopping.inventory.dto.StockResponse;
import com.onlineshopping.inventory.entity.Reservation;
import com.onlineshopping.inventory.entity.ReservationStatus;
import com.onlineshopping.inventory.entity.StockItem;
import com.onlineshopping.inventory.mapper.InventoryMapper;
import com.onlineshopping.inventory.repository.InventoryRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class InventoryService {
    private static final int EXPIRY_BATCH_SIZE = 100;

    private final InventoryRepository inventory;
    private final ProductServiceClient products;
    private final InventoryMapper mapper;
    private final Duration reservationTtl;

    public InventoryService(InventoryRepository inventory, ProductServiceClient products, InventoryMapper mapper,
            @Value("${app.reservations.ttl:PT15M}") Duration reservationTtl) {
        if (reservationTtl.isNegative() || reservationTtl.isZero()) {
            throw new IllegalStateException("Reservation TTL must be positive");
        }
        this.inventory = inventory;
        this.products = products;
        this.mapper = mapper;
        this.reservationTtl = reservationTtl;
    }

    @Transactional
    public StockResponse createStock(UUID productId, SetStockRequest request, String accessToken) {
        products.assertExists(productId, accessToken);
        Instant now = Instant.now();
        if (inventory.createStockIfAbsent(productId, request.availableQuantity(), now)) {
            return mapper.toResponse(inventory.findStock(productId).orElseThrow());
        }
        throw conflict("Stock already exists for product");
    }

    @Transactional
    public StockResponse adjustStock(UUID productId, AdjustStockRequest request, String accessToken) {
        products.assertExists(productId, accessToken);
        long delta = request.delta();
        if (delta == 0) {
            throw badRequest("Stock adjustment cannot be zero");
        }
        StockItem stock = inventory.lockStock(productId).orElseThrow(() -> notFound("Stock not found"));
        long available;
        try {
            available = Math.addExact(stock.availableQuantity(), delta);
        } catch (ArithmeticException exception) {
            throw badRequest("Stock adjustment is out of range");
        }
        if (available < 0) {
            throw conflict("Adjustment would make available stock negative");
        }
        try {
            Math.addExact(available, stock.reservedQuantity());
        } catch (ArithmeticException exception) {
            throw badRequest("Total stock is out of range");
        }
        StockItem adjusted = stock.withAvailable(available);
        inventory.updateStock(adjusted);
        return mapper.toResponse(adjusted);
    }

    @Transactional
    public StockResponse getStock(UUID productId) {
        return mapper.toResponse(inventory.findStock(productId).orElseThrow(() -> notFound("Stock not found")));
    }

    @Transactional
    public ReservationResponse reserve(ReserveRequest request) {
        Map<UUID, Long> requested = canonicalItems(request);
        Instant now = Instant.now();
        inventory.createReservationIfAbsent(request.orderId(), now);
        Reservation reservation = inventory.lockReservation(request.orderId())
                .orElseThrow(() -> new IllegalStateException("Reservation row was not created"));

        if (reservation.status() != ReservationStatus.PENDING) {
            Map<UUID, Long> recordedItems = inventory.findReservationItems(request.orderId());
            if (!recordedItems.equals(requested)) {
                throw conflict("Order ID already has a different reservation");
            }
            if (reservation.status() == ReservationStatus.RESERVED && !reservation.expiresAt().isAfter(now)) {
                reservation = expireReservation(reservation, recordedItems, now);
            }
            return mapper.toResponse(reservation, recordedItems);
        }

        List<StockItem> stocks = inventory.lockStocks(requested.keySet());
        if (stocks.size() != requested.size()) {
            throw notFound("Stock is not configured for every product");
        }
        Map<UUID, StockItem> stockByProduct = new LinkedHashMap<>();
        for (StockItem stock : stocks) {
            stockByProduct.put(stock.productId(), stock);
            long quantity = requested.get(stock.productId());
            if (stock.availableQuantity() < quantity) {
                throw conflict("Insufficient available stock");
            }
        }
        requested.forEach((productId, quantity) ->
                inventory.updateStock(stockByProduct.get(productId).reserve(quantity)));
        inventory.insertReservationItems(request.orderId(), requested);
        Instant expiresAt = now.plus(reservationTtl);
        inventory.updateReservation(request.orderId(), ReservationStatus.RESERVED, expiresAt, now);
        Reservation created = new Reservation(request.orderId(), ReservationStatus.RESERVED, expiresAt,
                reservation.createdAt(), now);
        return mapper.toResponse(created, requested);
    }

    @Transactional
    public ReservationResponse confirm(UUID orderId) {
        Reservation reservation = lockReservation(orderId);
        Map<UUID, Long> items = inventory.findReservationItems(orderId);
        if (reservation.status() == ReservationStatus.CONFIRMED) {
            return mapper.toResponse(reservation, items);
        }
        Instant now = Instant.now();
        if (reservation.status() == ReservationStatus.RESERVED && !reservation.expiresAt().isAfter(now)) {
            return mapper.toResponse(expireReservation(reservation, items, now), items);
        }
        if (reservation.status() == ReservationStatus.EXPIRED) {
            return mapper.toResponse(reservation, items);
        }
        if (reservation.status() != ReservationStatus.RESERVED) {
            throw conflict("Reservation is not active");
        }
        List<StockItem> stocks = lockStocks(items);
        for (StockItem stock : stocks) {
            inventory.updateStock(stock.confirm(items.get(stock.productId())));
        }
        inventory.updateReservation(orderId, ReservationStatus.CONFIRMED, reservation.expiresAt(), now);
        return mapper.toResponse(new Reservation(orderId, ReservationStatus.CONFIRMED, reservation.expiresAt(),
                reservation.createdAt(), now), items);
    }

    @Transactional
    public ReservationResponse release(UUID orderId) {
        Reservation reservation = lockReservation(orderId);
        Map<UUID, Long> items = inventory.findReservationItems(orderId);
        Instant now = Instant.now();
        if (reservation.status() == ReservationStatus.RESERVED && !reservation.expiresAt().isAfter(now)) {
            return mapper.toResponse(expireReservation(reservation, items, now), items);
        }
        if (reservation.status() == ReservationStatus.RELEASED
                || reservation.status() == ReservationStatus.EXPIRED) {
            return mapper.toResponse(reservation, items);
        }
        if (reservation.status() != ReservationStatus.RESERVED) {
            throw conflict("Confirmed reservation cannot be released");
        }
        releaseStock(items);
        inventory.updateReservation(orderId, ReservationStatus.RELEASED, reservation.expiresAt(), now);
        return mapper.toResponse(new Reservation(orderId, ReservationStatus.RELEASED, reservation.expiresAt(),
                reservation.createdAt(), now), items);
    }

    @Transactional
    public void expireDueReservations() {
        Instant now = Instant.now();
        List<Reservation> expired;
        do {
            expired = inventory.lockExpiredReservations(now, EXPIRY_BATCH_SIZE);
            for (Reservation reservation : expired) {
                Map<UUID, Long> items = inventory.findReservationItems(reservation.orderId());
                releaseStock(items);
                inventory.updateReservation(reservation.orderId(), ReservationStatus.EXPIRED,
                        reservation.expiresAt(), now);
            }
        } while (expired.size() == EXPIRY_BATCH_SIZE);
    }

    private Reservation lockReservation(UUID orderId) {
        return inventory.lockReservation(orderId).orElseThrow(() -> notFound("Reservation not found"));
    }

    private List<StockItem> lockStocks(Map<UUID, Long> items) {
        List<StockItem> stocks = inventory.lockStocks(items.keySet());
        if (stocks.size() != items.size()) {
            throw new IllegalStateException("Reserved product stock is missing");
        }
        return stocks;
    }

    private void releaseStock(Map<UUID, Long> items) {
        for (StockItem stock : lockStocks(items)) {
            inventory.updateStock(stock.release(items.get(stock.productId())));
        }
    }

    private Reservation expireReservation(Reservation reservation, Map<UUID, Long> items, Instant now) {
        releaseStock(items);
        inventory.updateReservation(reservation.orderId(), ReservationStatus.EXPIRED, reservation.expiresAt(), now);
        return new Reservation(reservation.orderId(), ReservationStatus.EXPIRED, reservation.expiresAt(),
                reservation.createdAt(), now);
    }

    private static Map<UUID, Long> canonicalItems(ReserveRequest request) {
        Map<UUID, Long> items = new TreeMap<>();
        for (var item : request.items()) {
            if (items.putIfAbsent(item.productId(), item.quantity()) != null) {
                throw badRequest("Each product may appear only once in a reservation");
            }
        }
        return items;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}
