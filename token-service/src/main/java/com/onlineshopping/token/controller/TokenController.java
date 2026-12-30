package com.onlineshopping.token.controller;

import java.util.UUID;

import com.onlineshopping.token.dto.LoginRequest;
import com.onlineshopping.token.dto.RefreshRequest;
import com.onlineshopping.token.dto.TokenResponse;
import com.onlineshopping.token.service.AuthenticationService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tokens")
public class TokenController {
    private final AuthenticationService authentication;

    public TokenController(AuthenticationService authentication) {
        this.authentication = authentication;
    }

    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return authentication.login(request);
    }

    @PostMapping("/refresh")
    public TokenResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return authentication.refresh(request.refreshToken());
    }

    /** Ends the refresh token family. Access tokens already issued stay valid until they expire. */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @SecurityRequirement(name = "bearer")
    public void logout(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody RefreshRequest request) {
        authentication.logout(request.refreshToken(), UUID.fromString(jwt.getSubject()));
    }
}
