package com.onlineshopping.user.dto;

public record CredentialCheckResponse(boolean valid, IdentityResponse user) {
}
