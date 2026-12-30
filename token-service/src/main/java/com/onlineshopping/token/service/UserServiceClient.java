package com.onlineshopping.token.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import com.onlineshopping.token.dto.Identity;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

/**
 * Both calls are read-only, so retrying them is safe. Every attempt picks an instance through the
 * load balancer. When user-service cannot be reached the fallback is a 503.
 */
@Component
public class UserServiceClient {
    private static final Logger log = LoggerFactory.getLogger(UserServiceClient.class);
    private static final String SERVICE_ID = "user-service";
    private static final String CREDENTIAL_HEADER = "X-Service-Credential";

    private final LoadBalancerClient loadBalancer;
    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;

    public UserServiceClient(LoadBalancerClient loadBalancer, RestClient.Builder builder,
            CircuitBreaker userServiceCircuitBreaker, Retry userServiceRetry,
            @Value("${app.internal.service-secret}") String serviceSecret) {
        if (serviceSecret.length() < 32) {
            throw new IllegalStateException("INTERNAL_SERVICE_SECRET must be at least 32 characters");
        }
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(1))
                .build());
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        this.loadBalancer = loadBalancer;
        this.restClient = builder.requestFactory(requestFactory)
                .defaultHeader(CREDENTIAL_HEADER, serviceSecret)
                .build();
        this.circuitBreaker = userServiceCircuitBreaker;
        this.retry = userServiceRetry;
    }

    public Optional<Identity> verifyCredentials(String email, String password) {
        return call(uri -> {
            Verification result = restClient.post()
                    .uri(uri)
                    .body(Map.of("email", email, "password", password))
                    .retrieve()
                    .body(Verification.class);
            return result != null && result.valid() ? Optional.of(result.user()) : Optional.empty();
        }, "/internal/credentials/verify");
    }

    public Optional<Identity> findIdentity(UUID userId) {
        return call(uri -> {
            try {
                return Optional.ofNullable(restClient.get().uri(uri).retrieve().body(Identity.class));
            } catch (HttpClientErrorException.NotFound exception) {
                return Optional.empty();
            }
        }, "/internal/users/" + userId);
    }

    private <T> T call(Function<URI, T> request, String path) {
        Supplier<T> attempt = () -> {
            ServiceInstance instance = loadBalancer.choose(SERVICE_ID);
            if (instance == null) {
                throw new NoInstanceException();
            }
            return request.apply(loadBalancer.reconstructURI(instance, URI.create("http://" + SERVICE_ID + path)));
        };
        try {
            return Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(circuitBreaker, attempt)).get();
        } catch (RuntimeException exception) {
            log.warn("user-service call failed: exceptionType={}, circuit={}", exception.getClass().getSimpleName(),
                    circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Authentication is temporarily unavailable");
        }
    }

    public static class NoInstanceException extends RuntimeException {
        NoInstanceException() {
            super("No user-service instance is available");
        }
    }

    private record Verification(boolean valid, Identity user) {
    }
}
