package com.onlineshopping.inventory.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.onlineshopping.inventory.dto.ReservationLineResponse;
import com.onlineshopping.inventory.dto.ReservationResponse;
import com.onlineshopping.inventory.dto.StockResponse;
import com.onlineshopping.inventory.entity.Reservation;
import com.onlineshopping.inventory.entity.StockItem;
import org.springframework.stereotype.Component;

@Component
public class InventoryMapper {
    public StockResponse toResponse(StockItem stock) {
        return new StockResponse(stock.productId(), stock.availableQuantity(), stock.reservedQuantity(),
                stock.updatedAt());
    }

    public ReservationResponse toResponse(Reservation reservation, Map<UUID, Long> items) {
        List<ReservationLineResponse> lines = items.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> new ReservationLineResponse(entry.getKey(), entry.getValue()))
                .toList();
        return new ReservationResponse(reservation.orderId(), reservation.status(), reservation.expiresAt(), lines);
    }
}
