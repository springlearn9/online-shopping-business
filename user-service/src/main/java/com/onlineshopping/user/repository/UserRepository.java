package com.onlineshopping.user.repository;

import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.user.entity.UserAccount;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface UserRepository extends JpaRepository<UserAccount, UUID> {
    boolean existsByEmail(String email);

    @EntityGraph(attributePaths = {"roles", "roles.authorities"})
    Optional<UserAccount> findByEmail(String email);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserAccount u where u.email = :email")
    Optional<UserAccount> findByEmailForLogin(String email);

    @EntityGraph(attributePaths = {"roles", "roles.authorities"})
    Optional<UserAccount> findWithRolesById(UUID id);
}
