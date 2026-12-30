package com.onlineshopping.user.dto;

import java.util.List;
import java.util.UUID;

public record IdentityResponse(UUID id, boolean enabled, List<String> roles, List<String> authorities) {
}
