package com.onlineshopping.order.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import com.onlineshopping.order.dto.CartClearRequest;
import com.onlineshopping.order.dto.CartResponse;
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
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@Component
public class CartServiceClient {
    private static final Logger log = LoggerFactory.getLogger(CartServiceClient.class);
    private final LoadBalancerClient loadBalancer;
    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final String cartPath;
    private final String serviceSecret;

    public CartServiceClient(LoadBalancerClient loadBalancer, RestClient.Builder builder,
            CircuitBreaker cartServiceCircuitBreaker, Retry cartServiceRetry,
            @Value("${app.cart-service.path:/api/carts}") String cartPath,
            @Value("${app.internal.service-secret}") String serviceSecret) {
        if (!cartPath.startsWith("/") || cartPath.endsWith("/")) {
            throw new IllegalStateException("Cart service path must start with / and not end with /");
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.loadBalancer = loadBalancer;
        this.restClient = builder.requestFactory(factory).build();
        this.circuitBreaker = cartServiceCircuitBreaker;
        this.retry = cartServiceRetry;
        this.cartPath = cartPath;
        this.serviceSecret = serviceSecret;
    }

    public CartResponse getCart(String accessToken) {
        Supplier<CartResponse> attempt = () -> {
            URI uri = serviceUri(cartPath);
            CartResponse response = restClient.get().uri(uri)
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .retrieve().body(CartResponse.class);
            if (response == null || response.items() == null) {
                throw new IllegalStateException("cart-service returned an incomplete cart");
            }
            return response;
        };
        try {
            return Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(circuitBreaker, attempt)).get();
        } catch (RuntimeException exception) {
            log.warn("cart-service read failed: exceptionType={}, circuit={}",
                    exception.getClass().getSimpleName(), circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Cart service is temporarily unavailable");
        }
    }

    public void clearUnchangedItems(UUID userId, CartClearRequest request) {
        Supplier<Void> attempt = () -> {
            URI uri = serviceUri("/internal/carts/" + userId + "/checkout/clear-unchanged-items");
            restClient.post().uri(uri)
                    .header("X-Service-Credential", serviceSecret)
                    .body(request)
                    .retrieve().toBodilessEntity();
            return null;
        };
        try {
            Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(circuitBreaker, attempt)).get();
        } catch (RuntimeException exception) {
            log.warn("cart-service cleanup failed: exceptionType={}, circuit={}",
                    exception.getClass().getSimpleName(), circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Cart service is temporarily unavailable");
        }
    }

    private URI serviceUri(String path) {
        ServiceInstance instance = loadBalancer.choose("cart-service");
        if (instance == null) {
            throw new NoServiceInstanceException();
        }
        return loadBalancer.reconstructURI(instance, URI.create("http://cart-service" + path));
    }

    public static class NoServiceInstanceException extends RuntimeException {
        public NoServiceInstanceException() {
            super("No cart-service instance is available");
        }
    }
}
