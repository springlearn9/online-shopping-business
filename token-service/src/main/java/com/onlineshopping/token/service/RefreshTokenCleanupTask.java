package com.onlineshopping.token.service;

import java.time.Instant;

import com.onlineshopping.token.repository.RefreshTokenRepository;
import com.onlineshopping.token.repository.TokenFamilyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class RefreshTokenCleanupTask {
    private static final Logger log = LoggerFactory.getLogger(RefreshTokenCleanupTask.class);

    private final RefreshTokenRepository tokens;
    private final TokenFamilyRepository families;

    public RefreshTokenCleanupTask(RefreshTokenRepository tokens, TokenFamilyRepository families) {
        this.tokens = tokens;
        this.families = families;
    }

    @Scheduled(fixedDelayString = "${app.refresh-token.cleanup-interval-ms:3600000}")
    @Transactional
    public void cleanupExpired() {
        Instant now = Instant.now();
        int removedTokens = tokens.deleteExpiredBefore(now);
        int removedFamilies = families.deleteExpiredBefore(now);
        if (removedTokens > 0 || removedFamilies > 0) {
            log.info("Removed expired refresh-token records: tokens={}, families={}", removedTokens,
                    removedFamilies);
        }
    }
}
