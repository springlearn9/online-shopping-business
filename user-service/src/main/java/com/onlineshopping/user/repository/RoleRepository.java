package com.onlineshopping.user.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.onlineshopping.user.entity.Role;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RoleRepository extends JpaRepository<Role, Long> {
    Optional<Role> findByName(String name);

    List<Role> findByNameIn(Collection<String> names);
}
