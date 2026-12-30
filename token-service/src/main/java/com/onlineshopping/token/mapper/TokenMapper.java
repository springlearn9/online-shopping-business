package com.onlineshopping.token.mapper;

import java.time.Duration;

import com.onlineshopping.token.dto.TokenResponse;
import org.springframework.stereotype.Component;

@Component
public class TokenMapper {
    public TokenResponse toResponse(String accessToken, Duration lifetime, String refreshToken) {
        return new TokenResponse(accessToken, "Bearer", lifetime.toSeconds(), refreshToken);
    }
}
