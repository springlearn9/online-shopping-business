package com.onlineshopping.token.repository;

import java.util.Optional;
import java.time.Instant;
import java.util.UUID;

import com.onlineshopping.token.entity.TokenFamily;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface TokenFamilyRepository extends JpaRepository<TokenFamily, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from TokenFamily f where f.id = :id")
    Optional<TokenFamily> findForUpdate(UUID id);

    @Modifying
    @Query("delete from TokenFamily f where f.expiresAt <= :now")
    int deleteExpiredBefore(Instant now);
}
