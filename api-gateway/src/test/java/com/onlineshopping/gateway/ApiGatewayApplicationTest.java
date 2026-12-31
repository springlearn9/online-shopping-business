package com.onlineshopping.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import reactor.core.publisher.Flux;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.location=file:../config-repo/api-gateway.yml",
        "spring.application.name=api-gateway",
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "spring.cloud.discovery.enabled=false",
        "management.health.redis.enabled=false",
        "management.tracing.export.zipkin.enabled=false"
})
class ApiGatewayApplicationTest {
    private static final String ISSUER = "http://online-shopping/token-service";
    private static final String AUDIENCE = "online-shopping-api";
    private static final RSAKey KEY = createKey();
    private static final HttpServer BACKEND = startBackend();

    @LocalServerPort
    private int port;

    @MockitoBean
    private ReactiveStringRedisTemplate redisTemplate;

    @Autowired
    private RouteDefinitionLocator routeDefinitions;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String baseUrl = "http://127.0.0.1:" + BACKEND.getAddress().getPort();
        registry.add("JWKS_URI", () -> baseUrl + "/jwks");
        for (String service : List.of("USER", "TOKEN", "PRODUCT", "INVENTORY", "CART", "ORDER", "PAYMENT")) {
            registry.add(service + "_SERVICE_URI", () -> baseUrl);
        }
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void allowRequests() {
        given(redisTemplate.execute(any(RedisScript.class), anyList(), anyList()))
                .willReturn(Flux.just(List.of(1L, 19L)));
    }

    @AfterAll
    static void stopBackend() {
        BACKEND.stop(0);
    }

    @Test
    void routesAllServicesWithAValidSignedToken() throws Exception {
        String token = token(Instant.now().plusSeconds(300));
        for (String path : List.of("/api/users/1", "/api/tokens/me", "/api/products/1",
                "/api/inventory/1", "/api/carts/1", "/api/orders/1", "/api/payments/1")) {
            HttpResponse<String> response = request("GET", path, token);
            assertThat(response.statusCode()).as(path).isEqualTo(200);
            assertThat(response.body()).isEqualTo(path);
        }
        HttpResponse<String> payment = request("POST", "/api/payments/1", token);
        assertThat(payment.statusCode()).isEqualTo(200);
        assertThat(payment.body()).isEqualTo("/api/payments/1");
    }

    @Test
    void onlySpecifiedPublicPathsAndMethodsBypassAuthentication() throws Exception {
        for (String path : List.of("/api/users/register", "/api/tokens/login", "/api/tokens/refresh")) {
            assertThat(request("POST", path, null).statusCode()).as(path).isEqualTo(200);
            assertThat(request("GET", path, null).statusCode()).as(path).isEqualTo(401);
        }
        assertThat(request("GET", "/actuator/health", null).statusCode()).isEqualTo(200);
        HttpResponse<String> response = request("GET", "/api/products/1", null);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        assertThat(response.body()).contains("\"status\":401", "\"message\":\"Authentication required\"");
    }

    @Test
    void rejectsMalformedExpiredAndUntrustedTokens() throws Exception {
        assertThat(request("GET", "/api/products/1", "invalid").statusCode()).isEqualTo(401);
        assertThat(request("GET", "/api/products/1", token(Instant.now().minusSeconds(120))).statusCode())
                .isEqualTo(401);
        assertThat(request("GET", "/api/products/1",
                token(Instant.now().plusSeconds(300), createKey())).statusCode()).isEqualTo(401);
    }

    @Test
    void rejectsTokensWithTheWrongIssuerOrAudience() throws Exception {
        Instant later = Instant.now().plusSeconds(300);
        assertThat(request("GET", "/api/products/1",
                token(later, KEY, "http://attacker", AUDIENCE, "CUSTOMER")).statusCode()).isEqualTo(401);
        assertThat(request("GET", "/api/products/1",
                token(later, KEY, ISSUER, "another-api", "CUSTOMER")).statusCode()).isEqualTo(401);
    }

    @Test
    void protectsAdminPathsAndNeverExposesInternalOnes() throws Exception {
        Instant later = Instant.now().plusSeconds(300);
        String customer = token(later);
        String admin = token(later, KEY, ISSUER, AUDIENCE, "ADMIN");
        assertThat(request("GET", "/api/users/admin/1", customer).statusCode()).isEqualTo(403);
        assertThat(request("GET", "/api/users/admin/1", admin).statusCode()).isEqualTo(200);
        assertThat(request("POST", "/internal/credentials/verify", null).statusCode()).isEqualTo(401);
        assertThat(request("POST", "/internal/credentials/verify", admin).statusCode()).isEqualTo(403);
    }

    @Test
    @SuppressWarnings("unchecked")
    void returnsJson429WhenRateLimiterDeniesRequest() throws Exception {
        given(redisTemplate.execute(any(RedisScript.class), anyList(), anyList()))
                .willReturn(Flux.just(List.of(0L, 0L)));
        HttpResponse<String> response = request("POST", "/api/tokens/login", null);
        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                value -> assertThat(value).startsWith("application/json"));
        assertThat(response.body()).contains("\"status\":429", "\"message\":\"Rate limit exceeded\"");
    }

    @Test
    void loginRouteHasAStrictClientAddressBudget() {
        RouteDefinition login = routeDefinitions.getRouteDefinitions().collectList().block().stream()
                .filter(route -> route.getId().equals("token-login"))
                .findFirst()
                .orElseThrow();

        assertThat(login.getFilters()).singleElement().satisfies(filter -> {
            assertThat(filter.getName()).isEqualTo("RequestRateLimiter");
            assertThat(filter.getArgs())
                    .containsEntry("key-resolver", "#{@loginClientAddressKeyResolver}")
                    .containsEntry("redis-rate-limiter.replenishRate", "1")
                    .containsEntry("redis-rate-limiter.burstCapacity", "5");
        });
        assertThat(login.getPredicates()).singleElement().satisfies(predicate ->
                assertThat(predicate.getArgs().values()).contains("/api/tokens/login"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void failsClosedWhenRedisIsUnavailable() throws Exception {
        given(redisTemplate.execute(any(RedisScript.class), anyList(), anyList()))
                .willReturn(Flux.error(new IllegalStateException("Redis unavailable")));
        HttpResponse<String> response = request("POST", "/api/tokens/login", null);
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("\"status\":503", "\"message\":\"Service unavailable\"");
    }

    private HttpResponse<String> request(String method, String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String token(Instant expiration) throws Exception {
        return token(expiration, KEY);
    }

    private static String token(Instant expiration, RSAKey signingKey) throws Exception {
        return token(expiration, signingKey, ISSUER, AUDIENCE, "CUSTOMER");
    }

    private static String token(Instant expiration, RSAKey signingKey, String issuer, String audience, String role)
            throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject("test-user")
                .issuer(issuer)
                .audience(audience)
                .claim("roles", List.of(role))
                .issueTime(new Date())
                .expirationTime(Date.from(expiration))
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(signingKey));
        return jwt.serialize();
    }

    private static RSAKey createKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("test-key").generate();
        } catch (Exception exception) {
            throw new IllegalStateException("Could not generate test key", exception);
        }
    }

    private static HttpServer startBackend() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/jwks", exchange -> {
                byte[] body = ("{\"keys\":[" + KEY.toPublicJWK().toJSONString() + "]}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(body);
                }
            });
            server.createContext("/api", exchange -> {
                byte[] body = exchange.getRequestURI().getPath().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start test backend", exception);
        }
    }
}
