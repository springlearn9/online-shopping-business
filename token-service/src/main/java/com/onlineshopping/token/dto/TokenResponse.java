package com.onlineshopping.token.dto;

public record TokenResponse(String accessToken, String tokenType, long expiresIn, String refreshToken) {
    @Override
    public String toString() {
        return "TokenResponse[redacted]";
    }
}
