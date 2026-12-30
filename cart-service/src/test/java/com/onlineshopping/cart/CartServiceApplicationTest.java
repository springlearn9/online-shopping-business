package com.onlineshopping.cart;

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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import com.onlineshopping.cart.service.InventoryServiceClient;
import com.onlineshopping.cart.service.ProductServiceClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.location=file:../config-repo/cart-service.yml",
        "spring.application.name=cart-service",
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "management.tracing.export.zipkin.enabled=false",
        "SERVICE_RATE_LIMIT=1000",
        "CART_DB_PASSWORD=test-cart-password",
        "INTERNAL_SERVICE_SECRET=test-internal-service-secret-that-is-long-enough"
})
class CartServiceApplicationTest {
    private static final String ISSUER = "http://online-shopping/token-service";
    private static final String AUDIENCE = "online-shopping-api";
    private static final RSAKey KEY = createKey();
    private static final BigDecimal PRODUCT_PRICE = new BigDecimal("12.50");
    private static final AtomicInteger PRODUCT_CALLS = new AtomicInteger();
    private static final AtomicInteger INVENTORY_CALLS = new AtomicInteger();
    private static final AtomicBoolean PRODUCT_FAILING = new AtomicBoolean();
    private static final AtomicBoolean INVENTORY_FAILING = new AtomicBoolean();
    private static final AtomicBoolean PRODUCT_MISSING = new AtomicBoolean();
    private static final AtomicLong AVAILABLE_QUANTITY = new AtomicLong(10);
    private static final HttpServer JWKS = startJwks();
    private static final HttpServer PRODUCT_SERVICE = startProductService();
    private static final HttpServer INVENTORY_SERVICE = startInventoryService();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    @Qualifier("productServiceCircuitBreaker")
    private CircuitBreaker productServiceCircuitBreaker;

    @Autowired
    @Qualifier("inventoryServiceCircuitBreaker")
    private CircuitBreaker inventoryServiceCircuitBreaker;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("JWKS_URI", () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/jwks");
        registry.add("spring.cloud.discovery.client.simple.instances.product-service[0].uri",
                () -> "http://127.0.0.1:" + PRODUCT_SERVICE.getAddress().getPort());
        registry.add("spring.cloud.discovery.client.simple.instances.inventory-service[0].uri",
                () -> "http://127.0.0.1:" + INVENTORY_SERVICE.getAddress().getPort());
    }

    @BeforeEach
    void resetState() {
        jdbc.update("DELETE FROM cart_checkout_clears");
        jdbc.update("DELETE FROM cart_items");
        PRODUCT_CALLS.set(0);
        INVENTORY_CALLS.set(0);
        PRODUCT_FAILING.set(false);
        INVENTORY_FAILING.set(false);
        PRODUCT_MISSING.set(false);
        AVAILABLE_QUANTITY.set(10);
        productServiceCircuitBreaker.reset();
        inventoryServiceCircuitBreaker.reset();
    }

    @AfterAll
    static void stopServers() {
        JWKS.stop(0);
        PRODUCT_SERVICE.stop(0);
        INVENTORY_SERVICE.stop(0);
    }

    @Test
    void cartCrudUsesOnlyTheJwtOwnerAndServerCatalogPrice() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID otherUser = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        String ownerToken = token(owner, ISSUER, AUDIENCE);
        String otherToken = token(otherUser, ISSUER, AUDIENCE);
        String addBody = """
                {"productId":"%s","quantity":1,"unitPrice":0.01,"userId":"%s"}
                """.formatted(productId, otherUser);

        HttpResponse<String> added = send("POST", "/api/carts/items", addBody, ownerToken);
        assertThat(added.statusCode()).isEqualTo(201);
        assertThat(json(added).get("unitPrice").decimalValue()).isEqualByComparingTo(PRODUCT_PRICE);
        assertThat(json(added).get("lineTotal").decimalValue()).isEqualByComparingTo(PRODUCT_PRICE);
        HttpResponse<String> incremented = send("POST", "/api/carts/items", addBody(productId, 1), ownerToken);
        assertThat(incremented.statusCode()).isEqualTo(201);
        assertThat(json(incremented).get("quantity").asLong()).isEqualTo(2);

        JsonNode otherCart = json(send("GET", "/api/carts", null, otherToken));
        assertThat(otherCart.get("items").size()).isZero();
        assertThat(send("PUT", "/api/carts/items/" + productId, "{\"quantity\":2}", otherToken).statusCode())
                .isEqualTo(404);
        assertThat(send("DELETE", "/api/carts/items/" + productId, null, otherToken).statusCode()).isEqualTo(404);
        assertThat(send("DELETE", "/api/carts", null, otherToken).statusCode()).isEqualTo(204);

        JsonNode ownerCart = json(send("GET", "/api/carts", null, ownerToken));
        assertThat(ownerCart.get("items").size()).isEqualTo(1);
        assertThat(ownerCart.get("items").get(0).get("quantity").asLong()).isEqualTo(2);
        assertThat(ownerCart.get("total").decimalValue()).isEqualByComparingTo(new BigDecimal("25.00"));

        HttpResponse<String> updated = send("PUT", "/api/carts/items/" + productId, "{\"quantity\":3}", ownerToken);
        assertThat(updated.statusCode()).isEqualTo(200);
        assertThat(json(updated).get("unitPrice").decimalValue()).isEqualByComparingTo(PRODUCT_PRICE);
        assertThat(json(updated).get("lineTotal").decimalValue())
                .isEqualByComparingTo(new BigDecimal("37.50"));
        assertThat(send("DELETE", "/api/carts/items/" + productId, null, ownerToken).statusCode()).isEqualTo(204);
        assertThat(json(send("GET", "/api/carts", null, ownerToken)).get("items").size()).isZero();

        assertThat(send("POST", "/api/carts/items", addBody, ownerToken).statusCode()).isEqualTo(201);
        assertThat(send("DELETE", "/api/carts", null, ownerToken).statusCode()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cart_items", Integer.class)).isZero();
    }

    @Test
    void addAndUpdateRequireAnActiveProductAndSufficientInventory() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        String accessToken = token(userId, ISSUER, AUDIENCE);
        AVAILABLE_QUANTITY.set(0);
        assertThat(send("POST", "/api/carts/items", addBody(productId, 1), accessToken).statusCode())
                .isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cart_items", Integer.class)).isZero();

        AVAILABLE_QUANTITY.set(1);
        assertThat(send("POST", "/api/carts/items", addBody(productId, 1), accessToken).statusCode()).isEqualTo(201);
        assertThat(send("PUT", "/api/carts/items/" + productId, "{\"quantity\":2}", accessToken).statusCode())
                .isEqualTo(409);
        PRODUCT_MISSING.set(true);
        assertThat(send("POST", "/api/carts/items", addBody(UUID.randomUUID(), 1), accessToken).statusCode())
                .isEqualTo(404);
    }

    @Test
    void unauthenticatedAndInvalidIssuerOrAudienceRequestsAreRejected() throws Exception {
        assertThat(send("GET", "/api/carts", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/carts", null, token(UUID.randomUUID(), "http://wrong-issuer", AUDIENCE))
                .statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/carts", null, token(UUID.randomUUID(), ISSUER, "wrong-audience"))
                .statusCode()).isEqualTo(401);
    }

    @Test
    void dependencyOutagesReturn503RetryAndOpenCircuitBreakers() throws Exception {
        String accessToken = token(UUID.randomUUID(), ISSUER, AUDIENCE);
        PRODUCT_FAILING.set(true);
        int callsBefore = PRODUCT_CALLS.get();
        assertThat(send("POST", "/api/carts/items", addBody(UUID.randomUUID(), 1), accessToken).statusCode())
                .isEqualTo(503);
        assertThat(PRODUCT_CALLS.get() - callsBefore).isGreaterThanOrEqualTo(2);
        for (int attempt = 0; attempt < 4; attempt++) {
            assertThat(send("POST", "/api/carts/items", addBody(UUID.randomUUID(), 1), accessToken).statusCode())
                    .isEqualTo(503);
        }
        assertThat(productServiceCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int callsAfterOpening = PRODUCT_CALLS.get();
        assertThat(send("POST", "/api/carts/items", addBody(UUID.randomUUID(), 1), accessToken).statusCode())
                .isEqualTo(503);
        assertThat(PRODUCT_CALLS.get()).isEqualTo(callsAfterOpening);

        PRODUCT_FAILING.set(false);
        productServiceCircuitBreaker.reset();
        INVENTORY_FAILING.set(true);
        callsBefore = INVENTORY_CALLS.get();
        assertThat(send("POST", "/api/carts/items", addBody(UUID.randomUUID(), 1), accessToken).statusCode())
                .isEqualTo(503);
        assertThat(INVENTORY_CALLS.get() - callsBefore).isGreaterThanOrEqualTo(2);
        for (int attempt = 0; attempt < 4; attempt++) {
            assertThat(send("POST", "/api/carts/items", addBody(UUID.randomUUID(), 1), accessToken).statusCode())
                    .isEqualTo(503);
        }
        assertThat(inventoryServiceCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    void publishesOnlyAuthenticatedCartOperationsInSwagger() throws Exception {
        HttpResponse<String> docs = send("GET", "/v3/api-docs", null, null);
        assertThat(docs.statusCode()).isEqualTo(200);
        assertThat(docs.body()).contains("/api/carts", "/api/carts/items/{productId}");
    }

    @Test
    void internalCheckoutCleanupSubtractsPaidQuantityOnceAndPreservesReaddedItems() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID readdOrderId = UUID.randomUUID();
        UUID paidOrderId = UUID.randomUUID();
        String ownerToken = token(userId, ISSUER, AUDIENCE);
        jdbc.update("""
                INSERT INTO cart_items (user_id, product_id, quantity, created_at, updated_at)
                VALUES (?, ?, 2, ?, ?)
                """, userId, productId, java.sql.Timestamp.from(Instant.now()),
                java.sql.Timestamp.from(Instant.now()));
        CartSnapshot initial = cartSnapshot(userId, productId);
        jdbc.update("DELETE FROM cart_items WHERE user_id = ? AND product_id = ?", userId, productId);
        jdbc.update("""
                INSERT INTO cart_items (user_id, product_id, quantity, created_at, updated_at)
                VALUES (?, ?, 2, ?, ?)
                """, userId, productId, java.sql.Timestamp.from(Instant.now()),
                java.sql.Timestamp.from(Instant.now()));
        CartSnapshot readded = cartSnapshot(userId, productId);
        assertThat(readded.itemId()).isNotEqualTo(initial.itemId());

        assertThat(sendInternal(userId, cleanupBody(readdOrderId, productId, initial), null).statusCode())
                .isEqualTo(401);
        assertThat(sendInternal(userId, cleanupBody(readdOrderId, productId, initial),
                "test-internal-service-secret-that-is-long-enough")
                .statusCode()).isEqualTo(204);
        JsonNode cart = json(send("GET", "/api/carts", null, ownerToken));
        assertThat(cart.get("items").get(0).get("quantity").asLong()).isEqualTo(2);
        assertThat(cart.get("items").get(0).get("itemId").asText()).isEqualTo(readded.itemId().toString());

        jdbc.update("""
                UPDATE cart_items
                SET quantity = 3, additions_total = additions_total + 1, revision = ?
                WHERE user_id = ? AND product_id = ?
                """, UUID.randomUUID(), userId, productId);
        String paidSnapshot = cleanupBody(paidOrderId, productId, readded);
        assertThat(sendInternal(userId, paidSnapshot, "test-internal-service-secret-that-is-long-enough")
                .statusCode()).isEqualTo(204);
        assertThat(sendInternal(userId, paidSnapshot, "test-internal-service-secret-that-is-long-enough")
                .statusCode()).isEqualTo(204);
        JsonNode remainingCart = json(send("GET", "/api/carts", null, ownerToken));
        assertThat(remainingCart.get("items").get(0).get("quantity").asLong()).isEqualTo(1);
    }

    private CartSnapshot cartSnapshot(UUID userId, UUID productId) {
        return jdbc.queryForObject("""
                SELECT item_id, revision, additions_total, edit_version
                FROM cart_items WHERE user_id = ? AND product_id = ?
                """, (result, row) -> new CartSnapshot(result.getObject("item_id", UUID.class),
                result.getObject("revision", UUID.class), result.getLong("additions_total"),
                result.getLong("edit_version")), userId, productId);
    }

    private static String cleanupBody(UUID orderId, UUID productId, CartSnapshot item) {
        return """
                {"orderId":"%s","items":[{"productId":"%s","quantity":2,"itemId":"%s",
                    "revision":"%s","additionsTotal":%d,"editVersion":%d}]}
                """.formatted(orderId, productId, item.itemId(), item.revision(),
                item.additionsTotal(), item.editVersion());
    }

    private record CartSnapshot(UUID itemId, UUID revision, long additionsTotal, long editVersion) {
    }

    private HttpResponse<String> send(String method, String path, String body, String accessToken) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (accessToken != null) {
            request.header("Authorization", "Bearer " + accessToken);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private HttpResponse<String> sendInternal(UUID userId, String body, String credential) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(
                "http://localhost:" + port + "/internal/carts/" + userId + "/checkout/clear-unchanged-items"))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (credential != null) {
            request.header("X-Service-Credential", credential);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private static String addBody(UUID productId, long quantity) {
        return """
                {"productId":"%s","quantity":%d}
                """.formatted(productId, quantity);
    }

    private static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }

    private static String token(UUID userId, String issuer, String audience) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(userId.toString())
                .issuer(issuer)
                .audience(audience)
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
            return new RSAKeyGenerator(2048).keyID("cart-test-key").generate();
        } catch (Exception exception) {
            throw new IllegalStateException("Could not generate test key", exception);
        }
    }

    private static HttpServer startJwks() {
        return startServer("/jwks", exchange -> {
            byte[] body = JSON.writeValueAsString(Map.of("keys", List.of(KEY.toPublicJWK().toJSONObject())))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
    }

    private static HttpServer startProductService() {
        return startServer("/api/products/", exchange -> {
            PRODUCT_CALLS.incrementAndGet();
            int status = PRODUCT_FAILING.get() ? 503 : PRODUCT_MISSING.get() ? 404 : 200;
            byte[] body = status == 200
                    ? JSON.writeValueAsString(Map.of(
                            "id", exchange.getRequestURI().getPath().substring("/api/products/".length()),
                            "name", "Test product",
                            "price", PRODUCT_PRICE,
                            "active", true))
                            .getBytes(StandardCharsets.UTF_8)
                    : new byte[0];
            sendResponse(exchange, status, body);
        });
    }

    private static HttpServer startInventoryService() {
        return startServer("/api/inventory/", exchange -> {
            INVENTORY_CALLS.incrementAndGet();
            int status = INVENTORY_FAILING.get() ? 503 : 200;
            byte[] body = status == 200
                    ? JSON.writeValueAsString(Map.of(
                            "productId", exchange.getRequestURI().getPath().substring("/api/inventory/".length()),
                            "availableQuantity", AVAILABLE_QUANTITY.get(),
                            "reservedQuantity", 0,
                            "updatedAt", Instant.now().toString()))
                            .getBytes(StandardCharsets.UTF_8)
                    : new byte[0];
            sendResponse(exchange, status, body);
        });
    }

    private static HttpServer startServer(String path, HttpHandler handler) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(path, handler);
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start cart-service test dependency", exception);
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
