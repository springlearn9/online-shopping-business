package com.onlineshopping.user.dto;

import java.util.Set;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

public record UpdateRolesRequest(@NotEmpty Set<@NotBlank String> roles) {
}
