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
public class ProductServiceClient {
    private static final Logger log = LoggerFactory.getLogger(ProductServiceClient.class);
    private static final String SERVICE_ID = "product-service";

    private final LoadBalancerClient loadBalancer;
    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final String productPath;

    public ProductServiceClient(LoadBalancerClient loadBalancer, RestClient.Builder builder,
            CircuitBreaker productServiceCircuitBreaker, Retry productServiceRetry,
            @Value("${app.product-service.path:/api/products/}") String productPath) {
        if (!productPath.startsWith("/") || !productPath.endsWith("/")) {
            throw new IllegalStateException("Product service path must start and end with /");
        }
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(1))
                .build());
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        this.loadBalancer = loadBalancer;
        this.restClient = builder.requestFactory(requestFactory).build();
        this.circuitBreaker = productServiceCircuitBreaker;
        this.retry = productServiceRetry;
        this.productPath = productPath;
    }

    public ProductDetails getProduct(UUID productId, String accessToken) {
        Supplier<ProductDetails> attempt = () -> {
            ServiceInstance instance = loadBalancer.choose(SERVICE_ID);
            if (instance == null) {
                throw new NoServiceInstanceException(SERVICE_ID);
            }
            URI uri = loadBalancer.reconstructURI(instance,
                    URI.create("http://" + SERVICE_ID + productPath + productId));
            ProductLookup result = restClient.get().uri(uri)
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .retrieve().body(ProductLookup.class);
            if (result == null || !productId.equals(result.id()) || result.name() == null || result.price() == null) {
                throw new IllegalStateException("product-service returned an incomplete product");
            }
            return new ProductDetails(result.id(), result.name(), result.price(), result.active());
        };
        try {
            return Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(circuitBreaker, attempt)).get();
        } catch (HttpClientErrorException.NotFound exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found");
        } catch (HttpClientErrorException exception) {
            log.warn("product-service rejected lookup: status={}, circuit={}",
                    exception.getStatusCode().value(), circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Product catalog could not validate the product");
        } catch (RuntimeException exception) {
            log.warn("product-service lookup failed: exceptionType={}, circuit={}",
                    exception.getClass().getSimpleName(), circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Product catalog is temporarily unavailable");
        }
    }

    public record ProductLookup(UUID id, String sku, String name, String description, java.math.BigDecimal price,
            boolean active, CategoryLookup category, Instant createdAt, Instant updatedAt) {
    }

    public record CategoryLookup(UUID id, String name, String description) {
    }

    public record ProductDetails(UUID id, String name, java.math.BigDecimal price, boolean active) {
    }

    public static class NoServiceInstanceException extends RuntimeException {
        public NoServiceInstanceException(String serviceId) {
            super("No " + serviceId + " instance is available");
        }
    }
}
