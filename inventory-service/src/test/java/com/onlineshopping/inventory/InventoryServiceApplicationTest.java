package com.onlineshopping.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.junit.jupiter.api.TestInstance;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.location=file:../config-repo/inventory-service.yml",
        "spring.application.name=inventory-service",
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "management.tracing.export.zipkin.enabled=false",
        "SERVICE_RATE_LIMIT=1000",
        "INVENTORY_DB_PASSWORD=test-inventory-password",
        "INTERNAL_SERVICE_SECRET=" + InventoryServiceApplicationTest.SERVICE_SECRET,
        "app.reservations.ttl=PT3S",
        "app.reservations.expiry-check-interval-ms=100"
})
class InventoryServiceApplicationTest {
    static final String SERVICE_SECRET = "test-only-inventory-service-secret";
    private static final String ISSUER = "http://online-shopping/token-service";
    private static final String AUDIENCE = "online-shopping-api";
    private static final RSAKey KEY = createKey();
    private static final AtomicInteger PRODUCT_CALLS = new AtomicInteger();
    private static final AtomicBoolean PRODUCT_FAILING = new AtomicBoolean();
    private static final AtomicBoolean PRODUCT_MISSING = new AtomicBoolean();
    private static final AtomicReference<String> LAST_PRODUCT_AUTH = new AtomicReference<>();
    private static final HttpServer JWKS = startJwks();
    private static final HttpServer PRODUCT_SERVICE = startProductService();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ScheduledAnnotationBeanPostProcessor scheduledTasks;

    @Autowired
    private CircuitBreaker productServiceCircuitBreaker;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("JWKS_URI", () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/jwks");
        registry.add("spring.cloud.discovery.client.simple.instances.product-service[0].uri",
                () -> "http://127.0.0.1:" + PRODUCT_SERVICE.getAddress().getPort());
    }

    @BeforeEach
    void resetState() {
        jdbc.update("DELETE FROM reservation_items");
        jdbc.update("DELETE FROM reservations");
        jdbc.update("DELETE FROM stock_items");
        PRODUCT_CALLS.set(0);
        PRODUCT_FAILING.set(false);
        PRODUCT_MISSING.set(false);
        LAST_PRODUCT_AUTH.set(null);
        productServiceCircuitBreaker.reset();
    }

    @AfterAll
    void stopServers() {
        scheduledTasks.destroy();
        JWKS.stop(0);
        PRODUCT_SERVICE.stop(0);
    }

    @Test
    void stockRequiresAuthenticationAndOnlyAdminCanCreateOrAdjustIt() throws Exception {
        UUID productId = UUID.randomUUID();
        String customer = token("CUSTOMER", ISSUER, AUDIENCE);
        String admin = token("ADMIN", ISSUER, AUDIENCE);
        String stockPath = "/api/inventory/" + productId;

        assertThat(send("GET", stockPath, null).statusCode()).isEqualTo(401);
        assertThat(send("POST", stockPath + "/stock", stockBody(5), "Authorization",
                "Bearer " + customer).statusCode()).isEqualTo(403);

        PRODUCT_MISSING.set(true);
        assertThat(send("POST", stockPath + "/stock", stockBody(5), "Authorization",
                "Bearer " + admin).statusCode()).isEqualTo(404);
        PRODUCT_MISSING.set(false);

        HttpResponse<String> created = send("POST", stockPath + "/stock", stockBody(5),
                "Authorization", "Bearer " + admin);
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(LAST_PRODUCT_AUTH.get()).isEqualTo("Bearer " + admin);
        assertThat(json(send("GET", stockPath, null, "Authorization", "Bearer " + customer))
                .get("availableQuantity").asLong()).isEqualTo(5);

        assertThat(send("PATCH", stockPath + "/stock", "{\"delta\":-6}",
                "Authorization", "Bearer " + admin).statusCode()).isEqualTo(409);
        HttpResponse<String> adjusted = send("PATCH", stockPath + "/stock", "{\"delta\":3}",
                "Authorization", "Bearer " + admin);
        assertThat(adjusted.statusCode()).isEqualTo(200);
        assertThat(json(adjusted).get("availableQuantity").asLong()).isEqualTo(8);
        assertThat(send("PATCH", stockPath + "/stock", "{\"delta\":-2}",
                "Authorization", "Bearer " + customer).statusCode()).isEqualTo(403);
    }

    @Test
    void concurrentOrdersCannotReserveTheLastUnitAndSameOrderIsIdempotent() throws Exception {
        UUID productId = UUID.randomUUID();
        String admin = token("ADMIN", ISSUER, AUDIENCE);
        assertThat(send("POST", "/api/inventory/" + productId + "/stock", stockBody(1),
                "Authorization", "Bearer " + admin).statusCode()).isEqualTo(201);

        UUID firstOrder = UUID.randomUUID();
        UUID secondOrder = UUID.randomUUID();
        String firstBody = reserveBody(firstOrder, productId, 1);
        String secondBody = reserveBody(secondOrder, productId, 1);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<HttpResponse<String>> first = executor.submit(() -> concurrentReserve(firstBody, ready, start));
            Future<HttpResponse<String>> second = executor.submit(() -> concurrentReserve(secondBody, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            HttpResponse<String> firstResponse = first.get(10, TimeUnit.SECONDS);
            HttpResponse<String> secondResponse = second.get(10, TimeUnit.SECONDS);

            List<HttpResponse<String>> responses = List.of(firstResponse, secondResponse);
            assertThat(responses.stream().map(HttpResponse::statusCode).toList())
                    .containsExactlyInAnyOrder(200, 409);
            HttpResponse<String> winner = responses.stream().filter(response -> response.statusCode() == 200)
                    .findFirst().orElseThrow();
            JsonNode reservation = json(winner);
            UUID winningOrder = UUID.fromString(reservation.get("orderId").asString());
            String winningBody = winningOrder.equals(firstOrder) ? firstBody : secondBody;

            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isEqualTo(1);
            JsonNode duplicate = json(send("POST", "/internal/reservations", winningBody,
                    "X-Service-Credential", SERVICE_SECRET));
            assertThat(duplicate.get("status").asString()).isEqualTo("RESERVED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isEqualTo(1);
            assertThat(json(send("GET", "/api/inventory/" + productId, null, "Authorization",
                    "Bearer " + token("CUSTOMER", ISSUER, AUDIENCE))).get("availableQuantity").asLong()).isZero();
            assertThat(jdbc.queryForObject("SELECT reserved_quantity FROM stock_items WHERE product_id = ?",
                    Long.class, productId)).isEqualTo(1L);

            JsonNode confirmed = json(send("POST", "/internal/reservations/" + winningOrder + "/confirm", null,
                    "X-Service-Credential", SERVICE_SECRET));
            assertThat(confirmed.get("status").asString()).isEqualTo("CONFIRMED");
            assertThat(json(send("POST", "/internal/reservations/" + winningOrder + "/confirm", null,
                    "X-Service-Credential", SERVICE_SECRET)).get("status").asString()).isEqualTo("CONFIRMED");
            assertThat(jdbc.queryForObject("SELECT reserved_quantity FROM stock_items WHERE product_id = ?",
                    Long.class, productId)).isZero();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void acceptsOrderServiceReservationContractAndRejectsOutOfContractRequests() throws Exception {
        UUID productId = UUID.randomUUID();
        String admin = token("ADMIN", ISSUER, AUDIENCE);
        assertThat(send("POST", "/api/inventory/" + productId + "/stock", stockBody(5),
                "Authorization", "Bearer " + admin).statusCode()).isEqualTo(201);

        String contractRequest = reserveBody(UUID.randomUUID(), productId, 2);
        HttpResponse<String> accepted = send("POST", "/internal/reservations", contractRequest,
                "X-Service-Credential", SERVICE_SECRET);
        assertThat(accepted.statusCode()).isEqualTo(200);
        assertThat(json(accepted).get("status").asString()).isEqualTo("RESERVED");

        assertThat(send("POST", "/internal/reservations",
                reserveBody(UUID.randomUUID(), productId, 0), "X-Service-Credential", SERVICE_SECRET)
                .statusCode()).isEqualTo(400);

        List<Map<String, Object>> oversizedItems = java.util.stream.IntStream.range(0, 101)
                .mapToObj(index -> Map.<String, Object>of(
                        "productId", UUID.randomUUID().toString(), "quantity", 1))
                .toList();
        String oversizedRequest = JSON.writeValueAsString(Map.of(
                "orderId", UUID.randomUUID().toString(), "items", oversizedItems));
        assertThat(send("POST", "/internal/reservations", oversizedRequest,
                "X-Service-Credential", SERVICE_SECRET).statusCode()).isEqualTo(400);
    }

    @Test
    void internalOperationsRequireServiceCredentialAndReservationsReleaseOrExpire() throws Exception {
        UUID productId = UUID.randomUUID();
        String admin = token("ADMIN", ISSUER, AUDIENCE);
        assertThat(send("POST", "/internal/reservations", reserveBody(UUID.randomUUID(), productId, 1))
                .statusCode()).isEqualTo(401);
        assertThat(send("POST", "/internal/reservations", reserveBody(UUID.randomUUID(), productId, 1),
                "X-Service-Credential", SERVICE_SECRET + "x").statusCode()).isEqualTo(401);
        assertThat(send("POST", "/internal/reservations", reserveBody(UUID.randomUUID(), productId, 1),
                "Authorization", "Bearer " + admin).statusCode()).isEqualTo(401);

        assertThat(send("POST", "/api/inventory/" + productId + "/stock", stockBody(2),
                "Authorization", "Bearer " + admin).statusCode()).isEqualTo(201);
        UUID releasedOrder = UUID.randomUUID();
        String releasedBody = reserveBody(releasedOrder, productId, 1);
        assertThat(send("POST", "/internal/reservations", releasedBody,
                "X-Service-Credential", SERVICE_SECRET).statusCode()).isEqualTo(200);
        assertThat(send("POST", "/internal/reservations", releasedBody,
                "X-Service-Credential", SERVICE_SECRET).statusCode()).isEqualTo(200);
        assertThat(send("POST", "/internal/reservations/" + releasedOrder + "/release", null,
                "X-Service-Credential", SERVICE_SECRET).statusCode()).isEqualTo(200);
        assertThat(send("POST", "/internal/reservations/" + releasedOrder + "/release", null,
                "X-Service-Credential", SERVICE_SECRET).statusCode()).isEqualTo(200);
        JsonNode available = json(send("GET", "/api/inventory/" + productId, null, "Authorization",
                "Bearer " + admin));
        assertThat(available.get("availableQuantity").asLong()).isEqualTo(2);
        assertThat(available.get("reservedQuantity").asLong()).isZero();

        UUID expiredOrder = UUID.randomUUID();
        assertThat(send("POST", "/internal/reservations",
                reserveBody(expiredOrder, productId, 1), "X-Service-Credential", SERVICE_SECRET)
                .statusCode()).isEqualTo(200);
        Thread.sleep(Duration.ofSeconds(4).toMillis());
        long expiryDeadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        String status = jdbc.queryForObject("SELECT status FROM reservations WHERE order_id = ?",
                String.class, expiredOrder);
        while (!"EXPIRED".equals(status) && System.nanoTime() < expiryDeadline) {
            Thread.sleep(100);
            status = jdbc.queryForObject("SELECT status FROM reservations WHERE order_id = ?",
                    String.class, expiredOrder);
        }
        assertThat(status).isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("SELECT available_quantity FROM stock_items WHERE product_id = ?",
                Long.class, productId)).isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT reserved_quantity FROM stock_items WHERE product_id = ?",
                Long.class, productId)).isZero();
    }

    @Test
    void retriesProductLookupsAndReturns503WhenTheCircuitOpens() throws Exception {
        PRODUCT_FAILING.set(true);
        String admin = token("ADMIN", ISSUER, AUDIENCE);
        int before = PRODUCT_CALLS.get();
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(send("POST", "/api/inventory/" + UUID.randomUUID() + "/stock", stockBody(1),
                    "Authorization", "Bearer " + admin).statusCode()).isEqualTo(503);
        }
        assertThat(productServiceCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int callsAfterOpening = PRODUCT_CALLS.get();
        assertThat(callsAfterOpening - before).isGreaterThanOrEqualTo(5);
        assertThat(send("POST", "/api/inventory/" + UUID.randomUUID() + "/stock", stockBody(1),
                "Authorization", "Bearer " + admin).statusCode()).isEqualTo(503);
        assertThat(PRODUCT_CALLS.get()).isEqualTo(callsAfterOpening);
    }

    @Test
    void publishesOnlyPublicCatalogOperationsInSwaggerAndValidatesJwtClaims() throws Exception {
        HttpResponse<String> docs = send("GET", "/v3/api-docs", null);
        assertThat(docs.statusCode()).isEqualTo(200);
        assertThat(docs.body()).contains("/api/inventory/{productId}").doesNotContain("/internal/reservations");
        assertThat(send("GET", "/api/inventory/" + UUID.randomUUID(), null, "Authorization",
                "Bearer " + token("CUSTOMER", "http://wrong-issuer", AUDIENCE)).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/inventory/" + UUID.randomUUID(), null, "Authorization",
                "Bearer " + token("CUSTOMER", ISSUER, "wrong-audience")).statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> concurrentReserve(String body, CountDownLatch ready, CountDownLatch start)
            throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Reservation concurrency test did not start");
        }
        return send("POST", "/internal/reservations", body, "X-Service-Credential", SERVICE_SECRET);
    }

    private HttpResponse<String> send(String method, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (headers.length > 0) {
            request.headers(headers);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private static String stockBody(long quantity) {
        return JSON.writeValueAsString(Map.of("availableQuantity", quantity));
    }

    private static String reserveBody(UUID orderId, UUID productId, long quantity) {
        return """
                {"orderId":"%s","items":[{"productId":"%s","quantity":%d}]}"""
                .formatted(orderId, productId, quantity);
    }

    private static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }

    private static String token(String role, String issuer, String audience) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(UUID.randomUUID().toString())
                .issuer(issuer)
                .audience(audience)
                .claim("roles", List.of(role))
                .issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    private static RSAKey createKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("inventory-test-key").generate();
        } catch (Exception exception) {
            throw new IllegalStateException("Could not generate test key", exception);
        }
    }

    private static HttpServer startJwks() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/jwks", exchange -> {
                byte[] body = JSON.writeValueAsString(Map.of("keys", List.of(KEY.toPublicJWK().toJSONObject())))
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start JWKS test server", exception);
        }
    }

    private static HttpServer startProductService() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/products/", exchange -> {
                PRODUCT_CALLS.incrementAndGet();
                LAST_PRODUCT_AUTH.set(exchange.getRequestHeaders().getFirst("Authorization"));
                int status = PRODUCT_FAILING.get() ? 500 : PRODUCT_MISSING.get() ? 404 : 200;
                byte[] body = status == 200 ? "{\"id\":\"product\"}".getBytes(StandardCharsets.UTF_8) : new byte[0];
                if (body.length > 0) {
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                }
                exchange.sendResponseHeaders(status, body.length);
                try (var output = exchange.getResponseBody()) {
                    if (body.length > 0) {
                        output.write(body);
                    }
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start product-service test double", exception);
        }
    }
}
