package com.onlineshopping.common;

import java.io.IOException;
import java.time.Duration;

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Per-instance ceiling on /api requests. Per-client limiting is done by the gateway.
 */
class RateLimitFilter extends OncePerRequestFilter {
    private final RateLimiter limiter;
    private final SecurityErrorHandler errors;

    RateLimitFilter(int requestsPerSecond, SecurityErrorHandler errors) {
        this.limiter = RateLimiter.of("api", RateLimiterConfig.custom()
                .limitForPeriod(requestsPerSecond)
                .limitRefreshPeriod(Duration.ofSeconds(1))
                .timeoutDuration(Duration.ZERO)
                .build());
        this.errors = errors;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(request.getContextPath() + "/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!limiter.acquirePermission()) {
            response.setHeader("Retry-After", "1");
            errors.write(response, HttpStatus.TOO_MANY_REQUESTS, "Rate limit exceeded");
            return;
        }
        chain.doFilter(request, response);
    }
}
