package com.onlineshopping.cart.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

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

@Component
public class InventoryServiceClient {
    private static final Logger log = LoggerFactory.getLogger(InventoryServiceClient.class);
    private static final String SERVICE_ID = "inventory-service";

    private final LoadBalancerClient loadBalancer;
    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final String inventoryPath;

    public InventoryServiceClient(LoadBalancerClient loadBalancer, RestClient.Builder builder,
            CircuitBreaker inventoryServiceCircuitBreaker, Retry inventoryServiceRetry,
            @Value("${app.inventory-service.path:/api/inventory/}") String inventoryPath) {
        if (!inventoryPath.startsWith("/") || !inventoryPath.endsWith("/")) {
            throw new IllegalStateException("Inventory service path must start and end with /");
        }
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(1))
                .build());
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        this.loadBalancer = loadBalancer;
        this.restClient = builder.requestFactory(requestFactory).build();
        this.circuitBreaker = inventoryServiceCircuitBreaker;
        this.retry = inventoryServiceRetry;
        this.inventoryPath = inventoryPath;
    }

    public long getAvailableQuantity(UUID productId, String accessToken) {
        Supplier<Long> attempt = () -> {
            ServiceInstance instance = loadBalancer.choose(SERVICE_ID);
            if (instance == null) {
                throw new NoServiceInstanceException(SERVICE_ID);
            }
            URI uri = loadBalancer.reconstructURI(instance,
                    URI.create("http://" + SERVICE_ID + inventoryPath + productId));
            StockLookup result = restClient.get().uri(uri)
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .retrieve().body(StockLookup.class);
            if (result == null || !productId.equals(result.productId()) || result.availableQuantity() < 0) {
                throw new IllegalStateException("inventory-service returned invalid stock");
            }
            return result.availableQuantity();
        };
        try {
            return Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(circuitBreaker, attempt)).get();
        } catch (HttpClientErrorException.NotFound exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Product has no inventory configured");
        } catch (HttpClientErrorException exception) {
            log.warn("inventory-service rejected lookup: status={}, circuit={}",
                    exception.getStatusCode().value(), circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Inventory service could not validate stock");
        } catch (RuntimeException exception) {
            log.warn("inventory-service lookup failed: exceptionType={}, circuit={}",
                    exception.getClass().getSimpleName(), circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Inventory service is temporarily unavailable");
        }
    }

    public record StockLookup(UUID productId, long availableQuantity, long reservedQuantity, Instant updatedAt) {
    }

    public static class NoServiceInstanceException extends RuntimeException {
        public NoServiceInstanceException(String serviceId) {
            super("No " + serviceId + " instance is available");
        }
    }
}
