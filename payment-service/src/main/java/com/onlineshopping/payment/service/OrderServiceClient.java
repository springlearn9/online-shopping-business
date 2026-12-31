package com.onlineshopping.payment.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import com.onlineshopping.payment.dto.OrderSnapshot;
import com.onlineshopping.payment.dto.PaymentResultRequest;
import com.onlineshopping.payment.dto.PaymentResultResponse;
import com.onlineshopping.payment.entity.PaymentOutcome;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@Component
public class OrderServiceClient {
    private static final Logger log = LoggerFactory.getLogger(OrderServiceClient.class);
    private final LoadBalancerClient loadBalancer;
    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final String serviceSecret;

    public OrderServiceClient(LoadBalancerClient loadBalancer, RestClient.Builder builder,
            CircuitBreaker orderServiceCircuitBreaker, Retry orderServiceRetry,
            @org.springframework.beans.factory.annotation.Value("${app.internal.service-secret}") String serviceSecret) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.loadBalancer = loadBalancer;
        this.restClient = builder.requestFactory(factory).build();
        this.circuitBreaker = orderServiceCircuitBreaker;
        this.retry = orderServiceRetry;
        this.serviceSecret = serviceSecret;
    }

    public OrderSnapshot getOrder(UUID orderId, String accessToken) {
        try {
            OrderSnapshot order = Retry.decorateSupplier(retry,
                    CircuitBreaker.decorateSupplier(circuitBreaker, () -> restClient.get()
                            .uri(serviceUri("/api/orders/" + orderId))
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                            .retrieve().body(OrderSnapshot.class))).get();
            if (order == null || order.id() == null || order.total() == null || order.status() == null) {
                throw new IllegalStateException("order-service returned an incomplete order");
            }
            return order;
        } catch (HttpClientErrorException.NotFound exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        } catch (HttpClientErrorException.Unauthorized exception) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Order authorization failed");
        } catch (HttpClientErrorException.Forbidden exception) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Order access denied");
        } catch (HttpClientErrorException exception) {
            log.warn("order-service rejected order lookup: status={}, exceptionType={}",
                    exception.getStatusCode().value(), exception.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Order service rejected the lookup");
        } catch (RuntimeException exception) {
            log.warn("order-service order lookup failed: exceptionType={}, circuit={}",
                    exception.getClass().getSimpleName(), circuitBreaker.getState());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Order service is temporarily unavailable");
        }
    }

    public PaymentResultResponse reportPayment(UUID orderId, UUID eventId, PaymentOutcome outcome) {
        PaymentResultResponse response = restClient.post()
                .uri(serviceUri("/internal/orders/" + orderId + "/payment-result"))
                .header("X-Service-Credential", serviceSecret)
                .body(new PaymentResultRequest(eventId, outcome))
                .retrieve().body(PaymentResultResponse.class);
        if (response == null || !orderId.equals(response.orderId()) || response.result() == null) {
            throw new IllegalStateException("order-service returned an incomplete payment result");
        }
        return response;
    }

    private URI serviceUri(String path) {
        ServiceInstance instance = loadBalancer.choose("order-service");
        if (instance == null) {
            throw new NoServiceInstanceException();
        }
        return loadBalancer.reconstructURI(instance, URI.create("http://order-service" + path));
    }

    public static class NoServiceInstanceException extends RuntimeException {
        public NoServiceInstanceException() {
            super("No order-service instance is available");
        }
    }
}
