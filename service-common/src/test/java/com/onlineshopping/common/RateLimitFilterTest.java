package com.onlineshopping.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import tools.jackson.databind.json.JsonMapper;

class RateLimitFilterTest {
    private final RateLimitFilter filter =
            new RateLimitFilter(1, new SecurityErrorHandler(JsonMapper.builder().build()));

    @Test
    void returns429OnceTheApiLimitIsSpentButLeavesOtherPathsAlone() throws Exception {
        assertThat(status("/api/a")).isEqualTo(200);
        assertThat(status("/api/a")).isEqualTo(429);
        assertThat(status("/actuator/health")).isEqualTo(200);
    }

    private int status(String path) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", path), response, new MockFilterChain());
        return response.getStatus();
    }
}
