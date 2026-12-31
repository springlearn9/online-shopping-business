package com.onlineshopping.payment.config;

import java.time.Duration;

import com.onlineshopping.payment.service.OrderServiceClient;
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
    CircuitBreaker orderServiceCircuitBreaker() {
        return CircuitBreaker.of("payment-order-service", CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(5)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(10))
                .permittedNumberOfCallsInHalfOpenState(3)
                .recordExceptions(ResourceAccessException.class, HttpServerErrorException.class,
                        OrderServiceClient.NoServiceInstanceException.class)
                .ignoreExceptions(HttpClientErrorException.class)
                .build());
    }

    @Bean
    Retry orderServiceRetry() {
        return Retry.of("payment-order-service", RetryConfig.custom()
                .maxAttempts(2)
                .waitDuration(Duration.ofMillis(200))
                .retryExceptions(ResourceAccessException.class, HttpServerErrorException.class,
                        OrderServiceClient.NoServiceInstanceException.class)
                .build());
    }
}
