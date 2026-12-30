package com.onlineshopping.order.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import com.onlineshopping.order.dto.ProductResponse;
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
    private final LoadBalancerClient loadBalancer;
    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final String path;

    public ProductServiceClient(LoadBalancerClient loadBalancer, RestClient.Builder builder,
            CircuitBreaker productServiceCircuitBreaker, Retry productServiceRetry,
            @Value("${app.product-service.path:/api/products/}") String path) {
        if (!path.startsWith("/") || !path.endsWith("/")) {
            throw new IllegalStateException("Product service path must start and end with /");
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.loadBalancer = loadBalancer;
        this.restClient = builder.requestFactory(factory).build();
        this.circuitBreaker = productServiceCircuitBreaker;
        this.retry = productServiceRetry;
        this.path = path;
    }

    public ProductResponse getProduct(UUID id, String accessToken) {
        Supplier<ProductResponse> attempt = () -> {
            ServiceInstance instance = loadBalancer.choose("product-service");
            if (instance == null) {
                throw new NoServiceInstanceException();
            }
            URI uri = loadBalancer.reconstructURI(instance, URI.create("http://product-service" + path + id));
            ProductResponse result = restClient.get().uri(uri)
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .retrieve().body(ProductResponse.class);
            if (result == null || !id.equals(result.id()) || result.name() == null || result.price() == null
                    || result.price().signum() < 0) {
                throw new IllegalStateException("product-service returned an incomplete product");
            }
            return result;
        };
        try {
            return Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(circuitBreaker, attempt)).get();
        } catch (HttpClientErrorException.NotFound exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A cart product is no longer available");
        } catch (HttpClientErrorException exception) {
            log.warn("product-service rejected order lookup: status={}, circuit={}",
                    exception.getStatusCode().value(), circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Product catalog could not validate the cart");
        } catch (RuntimeException exception) {
            log.warn("product-service order lookup failed: exceptionType={}, circuit={}",
                    exception.getClass().getSimpleName(), circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Product catalog is temporarily unavailable");
        }
    }

    public static class NoServiceInstanceException extends RuntimeException {
        public NoServiceInstanceException() {
            super("No product-service instance is available");
        }
    }
}
