package com.onlineshopping.user.controller;

import java.util.UUID;

import com.onlineshopping.user.dto.RegisterRequest;
import com.onlineshopping.user.dto.UpdateProfileRequest;
import com.onlineshopping.user.dto.UserResponse;
import com.onlineshopping.user.service.UserService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users")
public class UserController {
    private final UserService users;

    public UserController(UserService users) {
        this.users = users;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse register(@Valid @RequestBody RegisterRequest request) {
        return users.register(request);
    }

    @GetMapping("/me")
    @PreAuthorize("hasAuthority('profile:read')")
    @SecurityRequirement(name = "bearer")
    public UserResponse profile(@AuthenticationPrincipal Jwt jwt) {
        return users.get(UUID.fromString(jwt.getSubject()));
    }

    @PutMapping("/me")
    @PreAuthorize("hasAuthority('profile:write')")
    @SecurityRequirement(name = "bearer")
    public UserResponse updateProfile(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody UpdateProfileRequest request) {
        return users.updateProfile(UUID.fromString(jwt.getSubject()), request);
    }
}
