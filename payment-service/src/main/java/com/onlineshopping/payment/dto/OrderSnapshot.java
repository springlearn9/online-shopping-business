package com.onlineshopping.payment.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record OrderSnapshot(UUID id, String status, BigDecimal total) {
}
