package com.onlineshopping.inventory.controller;

import java.util.UUID;

import com.onlineshopping.inventory.dto.AdjustStockRequest;
import com.onlineshopping.inventory.dto.SetStockRequest;
import com.onlineshopping.inventory.dto.StockResponse;
import com.onlineshopping.inventory.service.InventoryService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory")
@SecurityRequirement(name = "bearer")
public class InventoryController {
    private final InventoryService inventory;

    public InventoryController(InventoryService inventory) {
        this.inventory = inventory;
    }

    @GetMapping("/{productId}")
    public StockResponse get(@PathVariable UUID productId) {
        return inventory.getStock(productId);
    }

    @PostMapping("/{productId}/stock")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public StockResponse create(@PathVariable UUID productId, @Valid @RequestBody SetStockRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return inventory.createStock(productId, request, jwt.getTokenValue());
    }

    @PatchMapping("/{productId}/stock")
    @PreAuthorize("hasRole('ADMIN')")
    public StockResponse adjust(@PathVariable UUID productId, @Valid @RequestBody AdjustStockRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return inventory.adjustStock(productId, request, jwt.getTokenValue());
    }
}
