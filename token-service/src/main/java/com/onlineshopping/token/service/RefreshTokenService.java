package com.onlineshopping.token.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.token.entity.RefreshToken;
import com.onlineshopping.token.entity.TokenFamily;
import com.onlineshopping.token.repository.RefreshTokenRepository;
import com.onlineshopping.token.repository.TokenFamilyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Opaque refresh tokens, stored only as SHA-256 hashes. A token is 256 random bits, so a fast
 * unsalted hash is sufficient. Every operation locks the family row, which serializes rotation,
 * replay and logout. Failures are returned, not thrown, so that revocations commit.
 */
@Service
public class RefreshTokenService {
    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);

    private final RefreshTokenRepository tokens;
    private final TokenFamilyRepository families;
    private final TransactionTemplate transaction;
    private final Duration lifetime;
    private final Duration familyLifetime;
    private final SecureRandom random = new SecureRandom();

    public RefreshTokenService(RefreshTokenRepository tokens, TokenFamilyRepository families,
            TransactionTemplate transaction,
            @Value("${app.refresh-token.lifetime:7d}") Duration lifetime,
            @Value("${app.refresh-token.family-lifetime:30d}") Duration familyLifetime) {
        this.tokens = tokens;
        this.families = families;
        this.transaction = transaction;
        this.lifetime = lifetime;
        this.familyLifetime = familyLifetime;
    }

    public String issue(UUID userId) {
        return transaction.execute(status -> {
            Instant now = Instant.now();
            TokenFamily family = families.save(new TokenFamily(userId, now, now.plus(familyLifetime)));
            return store(family, now);
        });
    }

    /** The owner of a usable token. Presenting an already used token revokes its family. */
    public Optional<UUID> userOf(String raw) {
        return transaction.execute(status -> usable(raw, Instant.now()).map(current -> current.family().getUserId()));
    }

    /** Consumes the token and returns its successor, or empty if it can no longer be used. */
    public Optional<String> rotate(String raw) {
        return transaction.execute(status -> {
            Instant now = Instant.now();
            return usable(raw, now).map(current -> {
                current.token().markUsed(now);
                return store(current.family(), now);
            });
        });
    }

    /** Revokes the token's family if it belongs to the given user. */
    public void revoke(String raw, UUID userId) {
        transaction.executeWithoutResult(status -> tokens.findFamilyId(hash(raw))
                .flatMap(families::findForUpdate)
                .filter(family -> family.getUserId().equals(userId))
                .ifPresent(family -> family.revoke(Instant.now())));
    }

    private Optional<Current> usable(String raw, Instant now) {
        String hash = hash(raw);
        TokenFamily family = tokens.findFamilyId(hash).flatMap(families::findForUpdate).orElse(null);
        if (family == null || !family.isActive(now)) {
            return Optional.empty();
        }
        RefreshToken token = tokens.findById(hash).orElseThrow();
        if (token.isUsed()) {
            family.revoke(now);
            log.warn("Refresh token reuse detected; family revoked: familyId={}, userId={}", family.getId(),
                    family.getUserId());
            return Optional.empty();
        }
        return token.isExpired(now) ? Optional.empty() : Optional.of(new Current(family, token));
    }

    private String store(TokenFamily family, Instant now) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant expiresAt = now.plus(lifetime);
        if (expiresAt.isAfter(family.getExpiresAt())) {
            expiresAt = family.getExpiresAt();
        }
        tokens.save(new RefreshToken(hash(raw), family.getId(), now, expiresAt));
        return raw;
    }

    static String hash(String raw) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record Current(TokenFamily family, RefreshToken token) {
    }
}
