package com.onlineshopping.cart.config;

import java.time.Duration;

import com.onlineshopping.cart.service.InventoryServiceClient;
import com.onlineshopping.cart.service.ProductServiceClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

@Configuration(proxyBeanMethods = false)
class ResilienceConfig {
    @Bean
    CircuitBreaker productServiceCircuitBreaker() {
        return circuitBreaker("product-service", ProductServiceClient.NoServiceInstanceException.class);
    }

    @Bean
    Retry productServiceRetry() {
        return retry("product-service", ProductServiceClient.NoServiceInstanceException.class);
    }

    @Bean
    CircuitBreaker inventoryServiceCircuitBreaker() {
        return circuitBreaker("inventory-service", InventoryServiceClient.NoServiceInstanceException.class);
    }

    @Bean
    Retry inventoryServiceRetry() {
        return retry("inventory-service", InventoryServiceClient.NoServiceInstanceException.class);
    }

    private static CircuitBreaker circuitBreaker(String name, Class<? extends Throwable> noInstanceException) {
        return CircuitBreaker.of(name, CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(5)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(10))
                .permittedNumberOfCallsInHalfOpenState(3)
                .recordExceptions(ResourceAccessException.class, HttpServerErrorException.class,
                        noInstanceException)
                .ignoreExceptions(HttpClientErrorException.class)
                .build());
    }

    private static Retry retry(String name, Class<? extends Throwable> noInstanceException) {
        return Retry.of(name, RetryConfig.custom()
                .maxAttempts(2)
                .waitDuration(Duration.ofMillis(200))
                .retryExceptions(ResourceAccessException.class, HttpServerErrorException.class,
                        noInstanceException)
                .build());
    }
}
