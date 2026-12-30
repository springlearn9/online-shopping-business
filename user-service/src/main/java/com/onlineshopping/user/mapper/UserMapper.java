package com.onlineshopping.user.mapper;

import java.util.List;

import com.onlineshopping.user.dto.IdentityResponse;
import com.onlineshopping.user.dto.UserResponse;
import com.onlineshopping.user.entity.Authority;
import com.onlineshopping.user.entity.Role;
import com.onlineshopping.user.entity.UserAccount;
import org.springframework.stereotype.Component;

@Component
public class UserMapper {
    public UserResponse toResponse(UserAccount user) {
        return new UserResponse(user.getId(), user.getEmail(), user.getFirstName(), user.getLastName(),
                roles(user), authorities(user));
    }

    public IdentityResponse toIdentity(UserAccount user) {
        return new IdentityResponse(user.getId(), user.isEnabled(), roles(user), authorities(user));
    }

    private static List<String> roles(UserAccount user) {
        return user.getRoles().stream().map(Role::getName).sorted().toList();
    }

    private static List<String> authorities(UserAccount user) {
        return user.getRoles().stream()
                .flatMap(role -> role.getAuthorities().stream())
                .map(Authority::getName)
                .distinct()
                .sorted()
                .toList();
    }
}
