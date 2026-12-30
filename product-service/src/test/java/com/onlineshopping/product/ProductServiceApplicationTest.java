package com.onlineshopping.product;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.Map;
import java.util.UUID;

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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.location=file:../config-repo/product-service.yml",
        "spring.application.name=product-service",
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "management.tracing.export.zipkin.enabled=false",
        "SERVICE_RATE_LIMIT=1000"
})
class ProductServiceApplicationTest {
    private static final String ISSUER = "http://online-shopping/token-service";
    private static final String AUDIENCE = "online-shopping-api";
    private static final RSAKey KEY = createKey();
    private static final HttpServer JWKS = startJwks();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("JWKS_URI", () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/jwks");
    }

    @BeforeEach
    void clearCatalog() {
        jdbc.update("delete from products");
        jdbc.update("delete from categories");
    }

    @AfterAll
    static void stopJwks() {
        JWKS.stop(0);
    }

    @Test
    void customersReadButOnlyAdminsCanChangeProductsAndCategories() throws Exception {
        String customer = token("CUSTOMER", ISSUER, AUDIENCE);
        String admin = token("ADMIN", ISSUER, AUDIENCE);
        assertThat(send("GET", "/api/products", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/products", null, token("CUSTOMER", "http://wrong-issuer", AUDIENCE))
                .statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/products", null, token("CUSTOMER", ISSUER, "wrong-audience"))
                .statusCode()).isEqualTo(401);

        assertThat(send("POST", "/api/products/categories", categoryBody("Books"), customer).statusCode())
                .isEqualTo(403);
        String category = createCategory("Books", admin);
        assertThat(send("GET", "/api/products/categories/" + category, null, customer).statusCode()).isEqualTo(200);
        String productBody = productBody("BOOK-1", "Blue book", "12.50", category, true);

        assertThat(send("POST", "/api/products", productBody, customer).statusCode()).isEqualTo(403);
        HttpResponse<String> created = send("POST", "/api/products", productBody, admin);
        assertThat(created.statusCode()).isEqualTo(201);
        String productId = json(created).get("id").asString();
        assertThat(send("GET", "/api/products/" + productId, null, customer).statusCode()).isEqualTo(200);
        assertThat(send("PUT", "/api/products/" + productId, productBody("BOOK-1", "Changed", "12.50",
                category, true), customer).statusCode()).isEqualTo(403);
        assertThat(send("DELETE", "/api/products/" + productId, null, customer).statusCode()).isEqualTo(403);

        assertThat(send("PUT", "/api/products/" + productId,
                productBody("BOOK-1", "Updated book", "15.00", category, true), admin).statusCode()).isEqualTo(200);
        assertThat(send("DELETE", "/api/products/" + productId, null, admin).statusCode()).isEqualTo(204);
        assertThat(send("PUT", "/api/products/categories/" + category, categoryBody("Reading"), admin).statusCode())
                .isEqualTo(200);
        assertThat(send("DELETE", "/api/products/categories/" + category, null, admin).statusCode()).isEqualTo(204);
    }

    @Test
    void searchesFiltersAndPaginatesProductsAndProtectsReferencedCategories() throws Exception {
        String admin = token("ADMIN", ISSUER, AUDIENCE);
        String customer = token("CUSTOMER", ISSUER, AUDIENCE);
        String category = createCategory("Stationery", admin);
        createProduct("PEN-1", "Blue pen", "5.00", category, true, admin);
        createProduct("PEN-2", "Blue pencil", "10.00", category, true, admin);
        createProduct("PEN-3", "Red pen", "15.00", category, false, admin);

        HttpResponse<String> filtered = send("GET",
                "/api/products?search=blue&categoryId=" + category + "&minPrice=5&maxPrice=10&active=true"
                        + "&page=0&size=1",
                null, customer);
        assertThat(filtered.statusCode()).isEqualTo(200);
        JsonNode filteredPage = json(filtered);
        assertThat(filteredPage.get("content").size()).isEqualTo(1);
        assertThat(filteredPage.get("totalElements").asLong()).isEqualTo(2);
        assertThat(filteredPage.get("totalPages").asInt()).isEqualTo(2);

        assertThat(send("GET", "/api/products?sort=passwordHash", null, customer).statusCode()).isEqualTo(400);
        assertThat(send("GET", "/api/products?minPrice=20&maxPrice=10", null, customer).statusCode())
                .isEqualTo(400);
        assertThat(send("DELETE", "/api/products/categories/" + category, null, admin).statusCode()).isEqualTo(409);

        HttpResponse<String> categories = send("GET", "/api/products/categories?search=station&page=0&size=10",
                null, customer);
        assertThat(json(categories).get("totalElements").asLong()).isEqualTo(1);
        assertThat(send("POST", "/api/products", productBody("BAD", "Invalid", "-1", category, true), admin)
                .statusCode()).isEqualTo(400);
    }

    @Test
    void publishesSwaggerDocumentationAndRequiresSignedJwtForReads() throws Exception {
        assertThat(send("GET", "/v3/api-docs", null, null).statusCode()).isEqualTo(200);
        assertThat(send("GET", "/v3/api-docs", null, null).body())
                .contains("/api/products", "/api/products/categories");
        assertThat(send("GET", "/api/products", null, "not-a-signed-token").statusCode()).isEqualTo(401);
    }

    private String createCategory(String name, String admin) throws Exception {
        HttpResponse<String> response = send("POST", "/api/products/categories", categoryBody(name), admin);
        assertThat(response.statusCode()).isEqualTo(201);
        return json(response).get("id").asString();
    }

    private void createProduct(String sku, String name, String price, String category, boolean active, String admin)
            throws Exception {
        assertThat(send("POST", "/api/products", productBody(sku, name, price, category, active), admin)
                .statusCode()).isEqualTo(201);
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

    private static String categoryBody(String name) {
        return JSON.writeValueAsString(Map.of("name", name, "description", "Category " + name));
    }

    private static String productBody(String sku, String name, String price, String category, boolean active) {
        return """
                {"sku":"%s","name":"%s","description":"Description","price":%s,"active":%s,"categoryId":"%s"}"""
                .formatted(sku, name, price, active, category);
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
            return new RSAKeyGenerator(2048).keyID("product-test-key").generate();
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
}
