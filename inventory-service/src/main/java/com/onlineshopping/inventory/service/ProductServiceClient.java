package com.onlineshopping.inventory.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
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
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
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

    public ProductServiceClient(LoadBalancerClient loadBalancer, RestClient.Builder builder,
            CircuitBreaker productServiceCircuitBreaker, Retry productServiceRetry,
            @Value("${app.product-service.url-path:/api/products/}") String productPath) {
        if (!productPath.startsWith("/") || !productPath.endsWith("/")) {
            throw new IllegalStateException("Product service URL path must start and end with /");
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

    private final String productPath;

    public void assertExists(UUID productId, String accessToken) {
        Supplier<Boolean> attempt = () -> {
            ServiceInstance instance = loadBalancer.choose(SERVICE_ID);
            if (instance == null) {
                throw new NoProductServiceInstanceException();
            }
            URI uri = loadBalancer.reconstructURI(instance,
                    URI.create("http://" + SERVICE_ID + productPath + productId));
            try {
                restClient.get().uri(uri).headers(headers -> headers.setBearerAuth(accessToken))
                        .retrieve().toBodilessEntity();
                return true;
            } catch (HttpClientErrorException.NotFound exception) {
                return false;
            }
        };
        boolean exists;
        try {
            exists = Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(circuitBreaker, attempt)).get();
        } catch (RuntimeException exception) {
            log.warn("product-service lookup failed: exceptionType={}, circuit={}",
                    exception.getClass().getSimpleName(), circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Product catalog is temporarily unavailable");
        }
        if (!exists) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found");
        }
    }

    public static class NoProductServiceInstanceException extends RuntimeException {
        public NoProductServiceInstanceException() {
            super("No product-service instance is available");
        }
    }
}
