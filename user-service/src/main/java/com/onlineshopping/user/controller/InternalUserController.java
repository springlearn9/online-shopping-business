package com.onlineshopping.user.controller;

import java.util.UUID;

import com.onlineshopping.user.dto.CredentialCheckRequest;
import com.onlineshopping.user.dto.CredentialCheckResponse;
import com.onlineshopping.user.dto.IdentityResponse;
import com.onlineshopping.user.service.UserService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Service-to-service API for token-service. The gateway has no route for /internal. */
@Hidden
@RestController
@RequestMapping("/internal")
public class InternalUserController {
    private final UserService users;

    public InternalUserController(UserService users) {
        this.users = users;
    }

    @PostMapping("/credentials/verify")
    public CredentialCheckResponse verify(@Valid @RequestBody CredentialCheckRequest request) {
        return users.checkCredentials(request);
    }

    @GetMapping("/users/{id}")
    public IdentityResponse identity(@PathVariable UUID id) {
        return users.identity(id);
    }
}
