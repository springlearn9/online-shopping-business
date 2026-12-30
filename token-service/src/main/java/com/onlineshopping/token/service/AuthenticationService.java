package com.onlineshopping.token.service;

import java.util.UUID;

import com.onlineshopping.token.dto.Identity;
import com.onlineshopping.token.dto.LoginRequest;
import com.onlineshopping.token.dto.TokenResponse;
import com.onlineshopping.token.mapper.TokenMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthenticationService {
    private final UserServiceClient users;
    private final AccessTokenIssuer accessTokens;
    private final RefreshTokenService refreshTokens;
    private final TokenMapper mapper;

    public AuthenticationService(UserServiceClient users, AccessTokenIssuer accessTokens,
            RefreshTokenService refreshTokens, TokenMapper mapper) {
        this.users = users;
        this.accessTokens = accessTokens;
        this.refreshTokens = refreshTokens;
        this.mapper = mapper;
    }

    public TokenResponse login(LoginRequest request) {
        Identity identity = users.verifyCredentials(request.email(), request.password())
                .orElseThrow(() -> unauthorized("Invalid email or password"));
        return response(identity, refreshTokens.issue(identity.id()));
    }

    public TokenResponse refresh(String refreshToken) {
        UUID userId = refreshTokens.userOf(refreshToken).orElseThrow(AuthenticationService::invalidRefreshToken);
        // Looked up before rotating, so an outage does not consume the caller's token.
        Identity identity = users.findIdentity(userId).filter(Identity::enabled).orElse(null);
        if (identity == null) {
            refreshTokens.revoke(refreshToken, userId);
            throw invalidRefreshToken();
        }
        String next = refreshTokens.rotate(refreshToken).orElseThrow(AuthenticationService::invalidRefreshToken);
        return response(identity, next);
    }

    public void logout(String refreshToken, UUID userId) {
        refreshTokens.revoke(refreshToken, userId);
    }

    private TokenResponse response(Identity identity, String refreshToken) {
        return mapper.toResponse(accessTokens.issue(identity), AccessTokenIssuer.LIFETIME, refreshToken);
    }

    private static ResponseStatusException invalidRefreshToken() {
        return unauthorized("Invalid refresh token");
    }

    private static ResponseStatusException unauthorized(String message) {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, message);
    }
}
