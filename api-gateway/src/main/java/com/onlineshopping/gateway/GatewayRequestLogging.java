package com.onlineshopping.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Mono;

@Component
class GatewayRequestLogging implements WebFilter {
    private static final Logger log = LoggerFactory.getLogger(GatewayRequestLogging.class);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        return chain.filter(exchange)
                .doFinally(signal -> log.info("Gateway request completed: status={}",
                        exchange.getResponse().getStatusCode()));
    }
}
