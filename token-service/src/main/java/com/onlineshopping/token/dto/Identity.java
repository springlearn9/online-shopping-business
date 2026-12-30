package com.onlineshopping.token.dto;

import java.util.List;
import java.util.UUID;

/** A user as reported by user-service. */
public record Identity(UUID id, boolean enabled, List<String> roles, List<String> authorities) {
}
