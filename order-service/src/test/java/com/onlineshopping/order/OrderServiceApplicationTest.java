package com.onlineshopping.order;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import com.onlineshopping.order.service.OrderService;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.location=file:../config-repo/order-service.yml",
        "spring.application.name=order-service",
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "management.tracing.export.zipkin.enabled=false",
        "SERVICE_RATE_LIMIT=1000",
        "ORDER_DB_PASSWORD=test-order-password",
        "INTERNAL_SERVICE_SECRET=test-internal-service-secret-that-is-long-enough",
        "ORDER_RECOVERY_INTERVAL_MS=60000"
})
class OrderServiceApplicationTest {
    private static final String ISSUER = "http://online-shopping/token-service";
    private static final String AUDIENCE = "online-shopping-api";
    private static final String SERVICE_SECRET = "test-internal-service-secret-that-is-long-enough";
    private static final RSAKey KEY = createKey();
    private static final UUID PRODUCT_ID = UUID.randomUUID();
    private static final UUID CART_ITEM_ID = UUID.randomUUID();
    private static final UUID CART_REVISION = UUID.randomUUID();
    private static final AtomicInteger PRODUCT_CALLS = new AtomicInteger();
    private static final AtomicInteger RESERVE_CALLS = new AtomicInteger();
    private static final AtomicInteger CONFIRM_CALLS = new AtomicInteger();
    private static final AtomicInteger RELEASE_CALLS = new AtomicInteger();
    private static final AtomicInteger CART_CLEAR_CALLS = new AtomicInteger();
    private static final AtomicBoolean INVENTORY_FAILING = new AtomicBoolean();
    private static final AtomicBoolean INVENTORY_REJECTING_RESERVATION = new AtomicBoolean();
    private static final AtomicBoolean CART_CLEAR_FAILING = new AtomicBoolean();
    private static final AtomicBoolean EXPIRE_ON_CONFIRM = new AtomicBoolean();
    private static final ConcurrentHashMap<UUID, String> RESERVATIONS = new ConcurrentHashMap<>();
    private static final AtomicReference<String> LAST_RESERVATION_REQUEST = new AtomicReference<>();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpServer JWKS = startJwks();
    private static final HttpServer CART_SERVICE = startCartService();
    private static final HttpServer PRODUCT_SERVICE = startProductService();
    private static final HttpServer INVENTORY_SERVICE = startInventoryService();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private OrderService orderService;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("JWKS_URI", () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/jwks");
        registry.add("spring.cloud.discovery.client.simple.instances.cart-service[0].uri",
                () -> "http://127.0.0.1:" + CART_SERVICE.getAddress().getPort());
        registry.add("spring.cloud.discovery.client.simple.instances.product-service[0].uri",
                () -> "http://127.0.0.1:" + PRODUCT_SERVICE.getAddress().getPort());
        registry.add("spring.cloud.discovery.client.simple.instances.inventory-service[0].uri",
                () -> "http://127.0.0.1:" + INVENTORY_SERVICE.getAddress().getPort());
    }

    @BeforeEach
    void resetState() {
        jdbc.update("DELETE FROM order_payment_events");
        jdbc.update("DELETE FROM orders");
        PRODUCT_CALLS.set(0);
        RESERVE_CALLS.set(0);
        CONFIRM_CALLS.set(0);
        RELEASE_CALLS.set(0);
        CART_CLEAR_CALLS.set(0);
        INVENTORY_FAILING.set(false);
        INVENTORY_REJECTING_RESERVATION.set(false);
        CART_CLEAR_FAILING.set(false);
        EXPIRE_ON_CONFIRM.set(false);
        RESERVATIONS.clear();
        LAST_RESERVATION_REQUEST.set(null);
    }

    @AfterAll
    static void stopServers() {
        JWKS.stop(0);
        CART_SERVICE.stop(0);
        PRODUCT_SERVICE.stop(0);
        INVENTORY_SERVICE.stop(0);
    }

    @Test
    void checkoutSnapshotsCatalogPriceReservesIdempotentlyAndScopesOrdersToJwtOwner() throws Exception {
        UUID userId = UUID.randomUUID();
        String accessToken = token(userId);
        HttpResponse<String> missingKey = send("POST", "/api/orders", null, accessToken, null, null);
        assertThat(missingKey.statusCode()).isEqualTo(400);

        HttpResponse<String> first = send("POST", "/api/orders", null, accessToken, "checkout-1", null);
        assertThat(first.statusCode()).isEqualTo(201);
        JsonNode created = json(first);
        UUID orderId = UUID.fromString(created.get("id").asText());
        assertThat(created.get("status").asText()).isEqualTo("PENDING_PAYMENT");
        assertThat(created.get("items").get(0).get("unitPrice").decimalValue())
                .isEqualByComparingTo(new BigDecimal("12.50"));
        assertThat(created.get("total").decimalValue()).isEqualByComparingTo(new BigDecimal("25.00"));
        assertThat(PRODUCT_CALLS.get()).isEqualTo(1);

        HttpResponse<String> replay = send("POST", "/api/orders", null, accessToken, "checkout-1", null);
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(json(replay).get("id").asText()).isEqualTo(orderId.toString());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        assertThat(RESERVE_CALLS.get()).isGreaterThanOrEqualTo(1);

        assertThat(json(send("GET", "/api/orders", null, accessToken, null, null)).size()).isEqualTo(1);
        assertThat(send("GET", "/api/orders/" + orderId, null, token(UUID.randomUUID()), null, null).statusCode())
                .isEqualTo(404);
    }

    @Test
    void paymentSuccessConfirmsInventoryAndIdempotentlyClearsTheCartSnapshot() throws Exception {
        UUID userId = UUID.randomUUID();
        String accessToken = token(userId);
        JsonNode created = json(send("POST", "/api/orders", null, accessToken, "checkout-success", null));
        UUID orderId = UUID.fromString(created.get("id").asText());
        UUID eventId = UUID.randomUUID();
        String callback = paymentBody(eventId, "SUCCESS");

        HttpResponse<String> result = send("POST", "/internal/orders/" + orderId + "/payment-result",
                callback, null, null, SERVICE_SECRET);
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(json(result).get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(json(result).get("result").asText()).isEqualTo("CONFIRMED");
        assertThat(CONFIRM_CALLS.get()).isEqualTo(1);
        assertThat(CART_CLEAR_CALLS.get()).isEqualTo(1);

        HttpResponse<String> replay = send("POST", "/internal/orders/" + orderId + "/payment-result",
                callback, null, null, SERVICE_SECRET);
        assertThat(json(replay).get("result").asText()).isEqualTo("CONFIRMED");
        assertThat(CONFIRM_CALLS.get()).isEqualTo(1);
        assertThat(CART_CLEAR_CALLS.get()).isEqualTo(1);

        HttpResponse<String> contradictory = send("POST", "/internal/orders/" + orderId + "/payment-result",
                paymentBody(eventId, "FAILURE"), null, null, SERVICE_SECRET);
        assertThat(contradictory.statusCode()).isEqualTo(409);
    }

    @Test
    void paymentFailureReleasesStockAndLateSuccessRequiresRefund() throws Exception {
        UUID userId = UUID.randomUUID();
        String accessToken = token(userId);
        JsonNode created = json(send("POST", "/api/orders", null, accessToken, "checkout-failure", null));
        UUID orderId = UUID.fromString(created.get("id").asText());

        HttpResponse<String> failed = send("POST", "/internal/orders/" + orderId + "/payment-result",
                paymentBody(UUID.randomUUID(), "FAILURE"), null, null, SERVICE_SECRET);
        assertThat(json(failed).get("status").asText()).isEqualTo("CANCELLED");
        assertThat(RELEASE_CALLS.get()).isEqualTo(1);

        HttpResponse<String> lateSuccess = send("POST", "/internal/orders/" + orderId + "/payment-result",
                paymentBody(UUID.randomUUID(), "SUCCESS"), null, null, SERVICE_SECRET);
        assertThat(json(lateSuccess).get("result").asText()).isEqualTo("REFUND_REQUIRED");
        assertThat(json(lateSuccess).get("refundRequired").asBoolean()).isTrue();
        assertThat(json(lateSuccess).get("status").asText()).isEqualTo("CANCELLED");
    }

    @Test
    void paymentSuccessAfterInventoryExpiryNeverConfirmsTheOrder() throws Exception {
        UUID userId = UUID.randomUUID();
        String accessToken = token(userId);
        JsonNode created = json(send("POST", "/api/orders", null, accessToken, "checkout-late", null));
        UUID orderId = UUID.fromString(created.get("id").asText());
        EXPIRE_ON_CONFIRM.set(true);

        HttpResponse<String> result = send("POST", "/internal/orders/" + orderId + "/payment-result",
                paymentBody(UUID.randomUUID(), "SUCCESS"), null, null, SERVICE_SECRET);
        assertThat(json(result).get("status").asText()).isEqualTo("EXPIRED");
        assertThat(json(result).get("result").asText()).isEqualTo("REFUND_REQUIRED");
        assertThat(json(result).get("refundRequired").asBoolean()).isTrue();
        assertThat(CART_CLEAR_CALLS.get()).isZero();
    }

    @Test
    void retryWithSameKeyRecoversAfterInventoryUnavailableMidCheckout() throws Exception {
        UUID userId = UUID.randomUUID();
        String accessToken = token(userId);
        INVENTORY_FAILING.set(true);

        HttpResponse<String> unavailable = send("POST", "/api/orders", null, accessToken, "checkout-recovery", null);
        assertThat(unavailable.statusCode()).isEqualTo(503);
        UUID persistedOrderId = jdbc.queryForObject(
                "SELECT id FROM orders WHERE user_id = ? AND idempotency_key = ?",
                UUID.class, userId, "checkout-recovery");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class)).isEqualTo(1);

        INVENTORY_FAILING.set(false);
        HttpResponse<String> recovered = send("POST", "/api/orders", null, accessToken, "checkout-recovery", null);
        assertThat(recovered.statusCode()).isEqualTo(201);
        assertThat(json(recovered).get("id").asText()).isEqualTo(persistedOrderId.toString());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
    }

    @Test
    void reservationRequestMatchesInventoryContract() throws Exception {
        UUID userId = UUID.randomUUID();
        HttpResponse<String> created = send("POST", "/api/orders", null, token(userId),
                "reservation-contract", null);

        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode request = JSON.readTree(LAST_RESERVATION_REQUEST.get());
        assertThat(request.size()).isEqualTo(2);
        assertThat(request.has("orderId")).isTrue();
        assertThat(request.has("items")).isTrue();
        assertThat(UUID.fromString(request.get("orderId").asText())).isNotNull();
        assertThat(request.get("items").isArray()).isTrue();
        assertThat(request.get("items").size()).isBetween(1, 100);
        JsonNode item = request.get("items").get(0);
        assertThat(item.size()).isEqualTo(2);
        assertThat(item.has("productId")).isTrue();
        assertThat(item.has("quantity")).isTrue();
        assertThat(UUID.fromString(item.get("productId").asText())).isNotNull();
        assertThat(item.get("quantity").isIntegralNumber()).isTrue();
        assertThat(item.get("quantity").longValue()).isPositive();
        assertThat(request.has("expiresAt")).isFalse();
    }

    @Test
    void permanentlyRejectedReservationIsNotRetriedByRecovery() throws Exception {
        INVENTORY_REJECTING_RESERVATION.set(true);
        UUID userId = UUID.randomUUID();

        HttpResponse<String> rejected = send("POST", "/api/orders", null, token(userId),
                "reservation-invalid", null);

        assertThat(rejected.statusCode()).isEqualTo(409);
        UUID orderId = jdbc.queryForObject("SELECT id FROM orders WHERE user_id = ? AND idempotency_key = ?",
                UUID.class, userId, "reservation-invalid");
        assertThat(jdbc.queryForObject("SELECT reservation_state FROM orders WHERE id = ?",
                String.class, orderId)).isEqualTo("FAILED");
        assertThat(RESERVE_CALLS.get()).isEqualTo(1);

        orderService.recoverPendingOrders();
        orderService.recoverPendingOrders();

        assertThat(RESERVE_CALLS.get()).isEqualTo(1);
    }

    @Test
    void paymentCallbackRetryRecoversAfterCartCleanupFails() throws Exception {
        UUID userId = UUID.randomUUID();
        String accessToken = token(userId);
        JsonNode created = json(send("POST", "/api/orders", null, accessToken, "cart-recovery", null));
        UUID orderId = UUID.fromString(created.get("id").asText());
        UUID eventId = UUID.randomUUID();
        String callback = paymentBody(eventId, "SUCCESS");
        CART_CLEAR_FAILING.set(true);

        HttpResponse<String> interrupted = send("POST", "/internal/orders/" + orderId + "/payment-result",
                callback, null, null, SERVICE_SECRET);
        assertThat(interrupted.statusCode()).isEqualTo(503);
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId))
                .isEqualTo("PENDING_PAYMENT");

        CART_CLEAR_FAILING.set(false);
        HttpResponse<String> retried = send("POST", "/internal/orders/" + orderId + "/payment-result",
                callback, null, null, SERVICE_SECRET);
        assertThat(json(retried).get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(json(retried).get("result").asText()).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId))
                .isEqualTo("CONFIRMED");
    }

    @Test
    void internalPaymentEndpointRequiresServiceCredential() throws Exception {
        HttpResponse<String> response = send("POST", "/internal/orders/" + UUID.randomUUID() + "/payment-result",
                paymentBody(UUID.randomUUID(), "SUCCESS"), null, null, null);
        assertThat(response.statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> send(String method, String path, String body, String accessToken,
            String idempotencyKey, String credential) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (accessToken != null) {
            request.header("Authorization", "Bearer " + accessToken);
        }
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        if (credential != null) {
            request.header("X-Service-Credential", credential);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private static String paymentBody(UUID eventId, String outcome) {
        return """
                {"eventId":"%s","outcome":"%s"}
                """.formatted(eventId, outcome);
    }

    private static JsonNode json(HttpResponse<String> response) throws IOException {
        return JSON.readTree(response.body());
    }

    private static String token(UUID userId) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(userId.toString())
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .claim("roles", List.of("CUSTOMER"))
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
            return new RSAKeyGenerator(2048).keyID("order-test-key").generate();
        } catch (Exception exception) {
            throw new IllegalStateException("Could not generate test key", exception);
        }
    }

    private static HttpServer startJwks() {
        return startServer("/jwks", exchange -> sendResponse(exchange, 200,
                JSON.writeValueAsString(Map.of("keys", List.of(KEY.toPublicJWK().toJSONObject())))
                        .getBytes(StandardCharsets.UTF_8)));
    }

    private static HttpServer startCartService() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/carts", exchange -> {
                byte[] body = """
                        {"items":[{"productId":"%s","quantity":2,"itemId":"%s","revision":"%s",
                            "additionsTotal":0,"editVersion":0,"unitPrice":1.00}]}
                        """.formatted(PRODUCT_ID, CART_ITEM_ID, CART_REVISION).getBytes(StandardCharsets.UTF_8);
                sendResponse(exchange, 200, body);
            });
            server.createContext("/internal/carts", exchange -> {
                if (!SERVICE_SECRET.equals(exchange.getRequestHeaders().getFirst("X-Service-Credential"))) {
                    sendResponse(exchange, 401, new byte[0]);
                    return;
                }
                CART_CLEAR_CALLS.incrementAndGet();
                if (CART_CLEAR_FAILING.get()) {
                    sendResponse(exchange, 503, new byte[0]);
                    return;
                }
                sendResponse(exchange, 204, new byte[0]);
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start cart-service test dependency", exception);
        }
    }

    private static HttpServer startProductService() {
        return startServer("/api/products/", exchange -> {
            PRODUCT_CALLS.incrementAndGet();
            byte[] body = JSON.writeValueAsString(Map.of(
                    "id", PRODUCT_ID.toString(),
                    "sku", "TEST-1",
                    "name", "Test product",
                    "price", new BigDecimal("12.50"),
                    "active", true)).getBytes(StandardCharsets.UTF_8);
            sendResponse(exchange, 200, body);
        });
    }

    private static HttpServer startInventoryService() {
        return startServer("/internal/reservations", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (INVENTORY_FAILING.get()) {
                sendResponse(exchange, 503, new byte[0]);
                return;
            }
            String status;
            UUID orderId;
            if (path.equals("/internal/reservations")) {
                RESERVE_CALLS.incrementAndGet();
                String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                LAST_RESERVATION_REQUEST.set(requestBody);
                if (INVENTORY_REJECTING_RESERVATION.get()) {
                    byte[] validationError = """
                            {"status":400,"error":"Bad Request","message":"Validation failed",
                             "fields":{"items[0].quantity":"must be greater than 0"}}
                            """.getBytes(StandardCharsets.UTF_8);
                    sendResponse(exchange, 400, validationError);
                    return;
                }
                JsonNode request = JSON.readTree(requestBody);
                orderId = UUID.fromString(request.get("orderId").asText());
                status = RESERVATIONS.computeIfAbsent(orderId, ignored -> "RESERVED");
            } else {
                String[] parts = path.split("/");
                orderId = UUID.fromString(parts[3]);
                if (path.endsWith("/confirm")) {
                    CONFIRM_CALLS.incrementAndGet();
                    status = EXPIRE_ON_CONFIRM.get() ? "EXPIRED" : "CONFIRMED";
                    RESERVATIONS.put(orderId, status);
                } else {
                    RELEASE_CALLS.incrementAndGet();
                    status = "RELEASED";
                    RESERVATIONS.put(orderId, status);
                }
            }
            byte[] body = JSON.writeValueAsString(Map.of(
                    "orderId", orderId.toString(),
                    "status", status,
                    "expiresAt", Instant.now().plusSeconds(900).toString(),
                    "items", List.of(Map.of("productId", PRODUCT_ID.toString(), "quantity", 2))))
                    .getBytes(StandardCharsets.UTF_8);
            sendResponse(exchange, 200, body);
        });
    }

    private static HttpServer startServer(String path, HttpHandler handler) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(path, handler);
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start order-service test dependency", exception);
        }
    }

    private static void sendResponse(com.sun.net.httpserver.HttpExchange exchange, int status, byte[] body)
            throws IOException {
        if (body.length > 0) {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
        }
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) {
            if (body.length > 0) {
                output.write(body);
            }
        }
    }

    @FunctionalInterface
    private interface HttpHandler extends com.sun.net.httpserver.HttpHandler {
    }
}
