package com.onlineshopping.gateway;

import java.net.InetSocketAddress;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.cloud.gateway.support.ConfigurationService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import reactor.core.publisher.Mono;

@Configuration(proxyBeanMethods = false)
class GatewayRateLimiting {
    @Bean
    @Primary
    KeyResolver clientAddressKeyResolver() {
        return exchange -> clientAddress(exchange);
    }

    @Bean
    KeyResolver loginClientAddressKeyResolver() {
        return exchange -> clientAddress(exchange).map(address -> "login:" + address);
    }

    private static Mono<String> clientAddress(org.springframework.web.server.ServerWebExchange exchange) {
        return Mono.justOrEmpty(exchange.getRequest().getRemoteAddress())
                .map(InetSocketAddress::getAddress)
                .map(address -> address.getHostAddress());
    }

    @Bean
    RedisRateLimiter redisRateLimiter(ReactiveStringRedisTemplate redisTemplate,
            @Qualifier(RedisRateLimiter.REDIS_SCRIPT_NAME) RedisScript<List<Long>> script,
            ConfigurationService configurationService) {
        return new FailClosedRedisRateLimiter(redisTemplate, script, configurationService);
    }

    private static final class FailClosedRedisRateLimiter extends RedisRateLimiter {
        private FailClosedRedisRateLimiter(ReactiveStringRedisTemplate redisTemplate, RedisScript<List<Long>> script,
                ConfigurationService configurationService) {
            super(redisTemplate, script, configurationService);
        }

        @Override
        public Mono<Response> isAllowed(String routeId, String id) {
            return super.isAllowed(routeId, id).flatMap(response -> {
                String remaining = response.getHeaders().get(getRemainingHeader());
                if (remaining == null || "-1".equals(remaining)) {
                    return Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
                }
                return Mono.just(response);
            });
        }
    }
}
