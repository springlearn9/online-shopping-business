package com.onlineshopping.cart.controller;

import java.util.UUID;

import com.onlineshopping.cart.dto.AddCartItemRequest;
import com.onlineshopping.cart.dto.CartItemResponse;
import com.onlineshopping.cart.dto.CartResponse;
import com.onlineshopping.cart.dto.UpdateCartItemRequest;
import com.onlineshopping.cart.service.CartService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/carts")
@SecurityRequirement(name = "bearer")
public class CartController {
    private final CartService carts;

    public CartController(CartService carts) {
        this.carts = carts;
    }

    @GetMapping
    public CartResponse get(@AuthenticationPrincipal Jwt jwt) {
        return carts.getCart(userId(jwt), jwt.getTokenValue());
    }

    @PostMapping("/items")
    @ResponseStatus(HttpStatus.CREATED)
    public CartItemResponse add(@Valid @RequestBody AddCartItemRequest request, @AuthenticationPrincipal Jwt jwt) {
        return carts.addItem(userId(jwt), request, jwt.getTokenValue());
    }

    @PutMapping("/items/{productId}")
    public CartItemResponse update(@PathVariable UUID productId, @Valid @RequestBody UpdateCartItemRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return carts.updateItem(userId(jwt), productId, request, jwt.getTokenValue());
    }

    @DeleteMapping("/items/{productId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID productId, @AuthenticationPrincipal Jwt jwt) {
        carts.removeItem(userId(jwt), productId);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clear(@AuthenticationPrincipal Jwt jwt) {
        carts.clearCart(userId(jwt));
    }

    private static UUID userId(Jwt jwt) {
        try {
            return UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "JWT subject must be a UUID");
        }
    }
}
