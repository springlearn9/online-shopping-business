package com.onlineshopping.order.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.function.Supplier;

import com.onlineshopping.common.ApiError;
import com.onlineshopping.order.dto.ReservationRequest;
import com.onlineshopping.order.dto.ReservationResponse;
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
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
public class InventoryServiceClient {
    private static final Logger log = LoggerFactory.getLogger(InventoryServiceClient.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern RESERVATION_FIELD =
            Pattern.compile("(?:orderId|items|items\\[\\d+\\]\\.(?:productId|quantity))");
    private static final Set<String> VALIDATION_MESSAGES = Set.of(
            "must not be null", "must not be empty", "must be greater than 0",
            "size must be between 0 and 100");
    private final LoadBalancerClient loadBalancer;
    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final String reservationsPath;
    private final String serviceSecret;

    public InventoryServiceClient(LoadBalancerClient loadBalancer, RestClient.Builder builder,
            CircuitBreaker inventoryServiceCircuitBreaker, Retry inventoryServiceRetry,
            @Value("${app.inventory-service.reservations-path:/internal/reservations}") String reservationsPath,
            @Value("${app.internal.service-secret}") String serviceSecret) {
        if (!reservationsPath.startsWith("/") || reservationsPath.endsWith("/")) {
            throw new IllegalStateException("Inventory reservations path must start with / and not end with /");
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.loadBalancer = loadBalancer;
        this.restClient = builder.requestFactory(factory).build();
        this.circuitBreaker = inventoryServiceCircuitBreaker;
        this.retry = inventoryServiceRetry;
        this.reservationsPath = reservationsPath;
        this.serviceSecret = serviceSecret;
    }

    public ReservationResponse reserve(ReservationRequest request) {
        return execute(() -> restClient.post().uri(serviceUri(reservationsPath))
                .header("X-Service-Credential", serviceSecret)
                .body(request).retrieve().body(ReservationResponse.class), "reservation");
    }

    public ReservationResponse confirm(UUID orderId) {
        return execute(() -> restClient.post().uri(serviceUri(reservationsPath + "/" + orderId + "/confirm"))
                .header("X-Service-Credential", serviceSecret)
                .retrieve().body(ReservationResponse.class), "confirmation");
    }

    public ReservationResponse release(UUID orderId) {
        return execute(() -> restClient.post().uri(serviceUri(reservationsPath + "/" + orderId + "/release"))
                .header("X-Service-Credential", serviceSecret)
                .retrieve().body(ReservationResponse.class), "release");
    }

    private ReservationResponse execute(Supplier<ReservationResponse> attempt, String operation) {
        try {
            ReservationResponse response = Retry.decorateSupplier(retry,
                    CircuitBreaker.decorateSupplier(circuitBreaker, attempt)).get();
            if (response == null || response.status() == null) {
                throw new IllegalStateException("inventory-service returned an incomplete " + operation);
            }
            return response;
        } catch (HttpClientErrorException.Conflict exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Inventory rejected the order reservation");
        } catch (HttpClientErrorException.BadRequest exception) {
            log.warn("inventory-service rejected order operation: status={}, operation={}, validationReason={}, circuit={}",
                    exception.getStatusCode().value(), operation, validationReason(exception),
                    circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Inventory rejected the order reservation");
        } catch (HttpClientErrorException exception) {
            log.warn("inventory-service rejected order operation: status={}, operation={}, circuit={}",
                    exception.getStatusCode().value(), operation, circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Inventory service rejected the order operation");
        } catch (RuntimeException exception) {
            log.warn("inventory-service order operation failed: exceptionType={}, operation={}, circuit={}",
                    exception.getClass().getSimpleName(), operation, circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Inventory service is temporarily unavailable");
        }
    }

    private static String validationReason(HttpClientErrorException.BadRequest exception) {
        try {
            ApiError error = JSON.readValue(exception.getResponseBodyAsByteArray(), ApiError.class);
            if (error == null || error.fields() == null) {
                return "Validation failed";
            }
            return error.fields().entrySet().stream()
                    .filter(field -> RESERVATION_FIELD.matcher(field.getKey()).matches())
                    .filter(field -> VALIDATION_MESSAGES.contains(field.getValue()))
                    .sorted(Map.Entry.comparingByKey())
                    .map(field -> field.getKey() + ": " + field.getValue())
                    .reduce((first, second) -> first + "; " + second)
                    .orElse("Validation failed");
        } catch (JacksonException exception1) {
            return "Validation failed";
        }
    }

    private URI serviceUri(String path) {
        ServiceInstance instance = loadBalancer.choose("inventory-service");
        if (instance == null) {
            throw new NoServiceInstanceException();
        }
        return loadBalancer.reconstructURI(instance, URI.create("http://inventory-service" + path));
    }

    public static class NoServiceInstanceException extends RuntimeException {
        public NoServiceInstanceException() {
            super("No inventory-service instance is available");
        }
    }
}
