package com.onlineshopping.token.repository;

import java.util.Optional;
import java.time.Instant;
import java.util.UUID;

import com.onlineshopping.token.entity.RefreshToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, String> {
    /** Returns only the id so that the token itself is loaded after the family is locked. */
    @Query("select t.familyId from RefreshToken t where t.tokenHash = :hash")
    Optional<UUID> findFamilyId(String hash);

    @Modifying
    @Query("delete from RefreshToken t where t.expiresAt <= :now")
    int deleteExpiredBefore(Instant now);
}
