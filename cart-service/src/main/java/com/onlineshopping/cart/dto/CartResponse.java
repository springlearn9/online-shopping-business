package com.onlineshopping.cart.dto;

import java.math.BigDecimal;
import java.util.List;

public record CartResponse(List<CartItemResponse> items, BigDecimal total) {
    public CartResponse {
        items = List.copyOf(items);
    }
}
