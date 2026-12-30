package com.onlineshopping.inventory.config;

import java.time.Duration;

import com.onlineshopping.inventory.service.ProductServiceClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

@Configuration(proxyBeanMethods = false)
class ResilienceConfig {
    @Bean
    CircuitBreaker productServiceCircuitBreaker() {
        return CircuitBreaker.of("product-service", CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(5)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(10))
                .permittedNumberOfCallsInHalfOpenState(3)
                .build());
    }

    @Bean
    Retry productServiceRetry() {
        return Retry.of("product-service", RetryConfig.custom()
                .maxAttempts(2)
                .waitDuration(Duration.ofMillis(200))
                .retryExceptions(ResourceAccessException.class, HttpServerErrorException.class,
                        ProductServiceClient.NoProductServiceInstanceException.class)
                .build());
    }
}
