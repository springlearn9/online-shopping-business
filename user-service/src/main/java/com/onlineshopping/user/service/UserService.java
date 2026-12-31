package com.onlineshopping.user.service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import com.onlineshopping.user.dto.CredentialCheckRequest;
import com.onlineshopping.user.dto.CredentialCheckResponse;
import com.onlineshopping.user.dto.IdentityResponse;
import com.onlineshopping.user.dto.RegisterRequest;
import com.onlineshopping.user.dto.UpdateProfileRequest;
import com.onlineshopping.user.dto.UserResponse;
import com.onlineshopping.user.entity.Role;
import com.onlineshopping.user.entity.UserAccount;
import com.onlineshopping.user.mapper.UserMapper;
import com.onlineshopping.user.repository.RoleRepository;
import com.onlineshopping.user.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class UserService {
    private static final int BCRYPT_MAX_BYTES = 72;
    private static final int MAX_FAILED_LOGIN_ATTEMPTS = 5;
    private static final Duration LOGIN_LOCKOUT_DURATION = Duration.ofMinutes(15);

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder passwordEncoder;
    private final UserMapper mapper;
    // Compared against when the email is unknown, so that timing does not reveal which accounts exist.
    private final String dummyHash;

    public UserService(UserRepository users, RoleRepository roles, PasswordEncoder passwordEncoder,
            UserMapper mapper) {
        this.users = users;
        this.roles = roles;
        this.passwordEncoder = passwordEncoder;
        this.mapper = mapper;
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public UserResponse register(RegisterRequest request) {
        if (tooLong(request.password())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password is longer than 72 bytes");
        }
        String email = normalize(request.email());
        if (users.existsByEmail(email)) {
            throw duplicateEmail();
        }
        Role customer = roles.findByName(Role.CUSTOMER)
                .orElseThrow(() -> new IllegalStateException("Default role is missing"));
        UserAccount user = new UserAccount(email, passwordEncoder.encode(request.password()),
                request.firstName().strip(), request.lastName().strip(), customer);
        try {
            return mapper.toResponse(users.saveAndFlush(user));
        } catch (DataIntegrityViolationException exception) {
            throw duplicateEmail();
        }
    }

    @Transactional
    public CredentialCheckResponse checkCredentials(CredentialCheckRequest request) {
        if (tooLong(request.password())) {
            return new CredentialCheckResponse(false, null);
        }
        UserAccount user = users.findByEmailForLogin(normalize(request.email())).orElse(null);
        boolean matches = passwordEncoder.matches(request.password(),
                user == null ? dummyHash : user.getPasswordHash());
        if (user == null || !matches || !user.isEnabled()) {
            if (user != null && user.isEnabled()) {
                user.recordFailedLogin(Instant.now(), MAX_FAILED_LOGIN_ATTEMPTS, LOGIN_LOCKOUT_DURATION);
            }
            return new CredentialCheckResponse(false, null);
        }
        if (user.isLocked(Instant.now())) {
            return new CredentialCheckResponse(false, null);
        }
        user.clearLoginFailures();
        return new CredentialCheckResponse(true, mapper.toIdentity(user));
    }

    public UserResponse get(UUID id) {
        return mapper.toResponse(find(id));
    }

    public IdentityResponse identity(UUID id) {
        return mapper.toIdentity(find(id));
    }

    @Transactional
    public UserResponse updateProfile(UUID id, UpdateProfileRequest request) {
        UserAccount user = find(id);
        user.rename(request.firstName().strip(), request.lastName().strip());
        return mapper.toResponse(user);
    }

    @Transactional
    public UserResponse updateRoles(UUID id, Set<String> names) {
        UserAccount user = find(id);
        List<Role> found = roles.findByNameIn(names);
        if (found.size() != names.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown role");
        }
        user.replaceRoles(Set.copyOf(found));
        return mapper.toResponse(user);
    }

    private UserAccount find(UUID id) {
        return users.findWithRolesById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
    }

    private static boolean tooLong(String password) {
        return password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES;
    }

    private static String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private static ResponseStatusException duplicateEmail() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Email is already registered");
    }
}
