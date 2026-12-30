package com.onlineshopping.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CredentialCheckRequest(
        @NotBlank @Size(max = 254) String email,
        @NotBlank @Size(max = 72) String password) {
    @Override
    public String toString() {
        return "CredentialCheckRequest[redacted]";
    }
}
