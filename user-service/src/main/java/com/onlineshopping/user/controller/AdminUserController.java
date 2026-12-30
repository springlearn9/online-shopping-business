package com.onlineshopping.user.controller;

import java.util.UUID;

import com.onlineshopping.user.dto.UpdateRolesRequest;
import com.onlineshopping.user.dto.UserResponse;
import com.onlineshopping.user.service.UserService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users/admin")
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = "bearer")
public class AdminUserController {
    private final UserService users;

    public AdminUserController(UserService users) {
        this.users = users;
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('user:read')")
    public UserResponse get(@PathVariable UUID id) {
        return users.get(id);
    }

    @PutMapping("/{id}/roles")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('role:manage')")
    public UserResponse updateRoles(@PathVariable UUID id, @Valid @RequestBody UpdateRolesRequest request) {
        return users.updateRoles(id, request.roles());
    }
}
