package com.onlineshopping.cart.controller;

import java.util.UUID;

import com.onlineshopping.cart.dto.ClearCheckedOutItemsRequest;
import com.onlineshopping.cart.service.CartService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequestMapping("/internal/carts")
public class InternalCartController {
    private final CartService carts;

    public InternalCartController(CartService carts) {
        this.carts = carts;
    }

    @PostMapping("/{userId}/checkout/clear-unchanged-items")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearCheckedOutItems(@PathVariable UUID userId,
            @Valid @RequestBody ClearCheckedOutItemsRequest request) {
        carts.clearCheckedOutItems(userId, request);
    }
}
