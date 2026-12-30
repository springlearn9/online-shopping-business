package com.onlineshopping.token.entity;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** All refresh tokens descending from one login; revoking the family revokes them all. */
@Entity
@Table(name = "token_families")
public class TokenFamily {
    @Id
    private UUID id;
    private UUID userId;
    private Instant createdAt;
    private Instant expiresAt;
    private Instant revokedAt;

    protected TokenFamily() {
    }

    public TokenFamily(UUID userId, Instant createdAt, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public void revoke(Instant now) {
        if (revokedAt == null) {
            revokedAt = now;
        }
    }

    public boolean isActive(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt);
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
