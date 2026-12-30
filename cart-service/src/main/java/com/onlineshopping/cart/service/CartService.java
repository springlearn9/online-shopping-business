package com.onlineshopping.cart.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.onlineshopping.cart.dto.AddCartItemRequest;
import com.onlineshopping.cart.dto.CartItemResponse;
import com.onlineshopping.cart.dto.CartResponse;
import com.onlineshopping.cart.dto.ClearCheckedOutItemsRequest;
import com.onlineshopping.cart.dto.UpdateCartItemRequest;
import com.onlineshopping.cart.entity.CartItem;
import com.onlineshopping.cart.repository.CartRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CartService {
    private final CartRepository carts;
    private final ProductServiceClient products;
    private final InventoryServiceClient inventory;

    public CartService(CartRepository carts, ProductServiceClient products, InventoryServiceClient inventory) {
        this.carts = carts;
        this.products = products;
        this.inventory = inventory;
    }

    public CartResponse getCart(UUID userId, String accessToken) {
        List<CartItemResponse> items = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (CartItem item : carts.findByUserId(userId)) {
            ProductServiceClient.ProductDetails product = products.getProduct(item.productId(), accessToken);
            CartItemResponse response = response(item, product);
            items.add(response);
            total = total.add(response.lineTotal());
        }
        return new CartResponse(items, total);
    }

    public CartItemResponse addItem(UUID userId, AddCartItemRequest request, String accessToken) {
        ProductServiceClient.ProductDetails product = purchasableProduct(request.productId(), accessToken);
        long available = inventory.getAvailableQuantity(request.productId(), accessToken);
        CartItem updated = carts.addWithinAvailability(userId, request.productId(), request.quantity(), available,
                Instant.now()).orElseThrow(() -> conflict("Requested quantity exceeds available stock"));
        return response(updated, product);
    }

    public CartItemResponse updateItem(UUID userId, UUID productId, UpdateCartItemRequest request, String accessToken) {
        ProductServiceClient.ProductDetails product = purchasableProduct(productId, accessToken);
        long available = inventory.getAvailableQuantity(productId, accessToken);
        if (request.quantity() > available) {
            throw conflict("Requested quantity exceeds available stock");
        }
        CartItem updated = carts.updateQuantity(userId, productId, request.quantity(), Instant.now())
                .orElseThrow(() -> notFound("Cart item not found"));
        return response(updated, product);
    }

    public void removeItem(UUID userId, UUID productId) {
        if (!carts.remove(userId, productId)) {
            throw notFound("Cart item not found");
        }
    }

    public void clearCart(UUID userId) {
        carts.clear(userId);
    }

    @Transactional
    public void clearCheckedOutItems(UUID userId, ClearCheckedOutItemsRequest request) {
        if (request.items().stream().map(item -> item.productId()).distinct().count() != request.items().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each product may appear only once");
        }
        if (!carts.claimCheckoutClear(userId, request.orderId())) {
            return;
        }
        for (var item : request.items()) {
            carts.removePaidQuantity(userId, new CartRepository.CheckoutItem(item.productId(), item.quantity(),
                    item.itemId(), item.revision(), item.additionsTotal(), item.editVersion()));
        }
    }

    private ProductServiceClient.ProductDetails purchasableProduct(UUID productId, String accessToken) {
        ProductServiceClient.ProductDetails product = products.getProduct(productId, accessToken);
        if (!product.active()) {
            throw conflict("Inactive products cannot be added to a cart");
        }
        return product;
    }

    private static CartItemResponse response(CartItem item, ProductServiceClient.ProductDetails product) {
        BigDecimal lineTotal = product.price().multiply(BigDecimal.valueOf(item.quantity()));
        return new CartItemResponse(item.productId(), product.name(), product.active(), item.quantity(),
                item.itemId(), item.revision(), item.additionsTotal(), item.editVersion(), product.price(),
                lineTotal, item.updatedAt());
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}
