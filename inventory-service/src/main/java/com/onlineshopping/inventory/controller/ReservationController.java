package com.onlineshopping.inventory.controller;

import java.util.UUID;

import com.onlineshopping.inventory.dto.ReservationResponse;
import com.onlineshopping.inventory.dto.ReserveRequest;
import com.onlineshopping.inventory.service.InventoryService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequestMapping("/internal/reservations")
public class ReservationController {
    private final InventoryService inventory;

    public ReservationController(InventoryService inventory) {
        this.inventory = inventory;
    }

    @PostMapping
    public ReservationResponse reserve(@Valid @RequestBody ReserveRequest request) {
        return inventory.reserve(request);
    }

    @PostMapping("/{orderId}/confirm")
    public ReservationResponse confirm(@PathVariable UUID orderId) {
        return inventory.confirm(orderId);
    }

    @PostMapping("/{orderId}/release")
    public ReservationResponse release(@PathVariable UUID orderId) {
        return inventory.release(orderId);
    }
}
