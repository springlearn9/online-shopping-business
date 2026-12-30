package com.onlineshopping.user.repository;

import java.util.Optional;
import java.util.UUID;

import com.onlineshopping.user.entity.UserAccount;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<UserAccount, UUID> {
    boolean existsByEmail(String email);

    @EntityGraph(attributePaths = {"roles", "roles.authorities"})
    Optional<UserAccount> findByEmail(String email);

    @EntityGraph(attributePaths = {"roles", "roles.authorities"})
    Optional<UserAccount> findWithRolesById(UUID id);
}
