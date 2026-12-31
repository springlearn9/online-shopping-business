package com.onlineshopping.token;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.onlineshopping.token.service.RefreshTokenCleanupTask;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.location=file:../config-repo/token-service.yml",
        "spring.application.name=token-service",
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "management.tracing.export.zipkin.enabled=false",
        "SERVICE_RATE_LIMIT=1000",
        "INTERNAL_SERVICE_SECRET=" + TokenServiceApplicationTest.SECRET
})
class TokenServiceApplicationTest {
    static final String SECRET = "test-only-internal-service-secret-value";
    private static final UUID USER_ID = UUID.randomUUID();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static volatile boolean failing;
    private static volatile boolean enabled = true;
    private static final HttpServer USER_SERVICE = startUserService();
    private static final Path PRIVATE_KEY = writePrivateKey();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RefreshTokenCleanupTask cleanupTask;

    @Autowired
    private CircuitBreaker circuitBreaker;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("JWT_PRIVATE_KEY_LOCATION", () -> PRIVATE_KEY.toUri().toString());
        registry.add("spring.cloud.discovery.client.simple.instances.user-service[0].uri",
                () -> "http://127.0.0.1:" + USER_SERVICE.getAddress().getPort());
    }

    @BeforeEach
    void healthyUserService() {
        failing = false;
        enabled = true;
        circuitBreaker.reset();
    }

    @AfterAll
    static void cleanUp() throws IOException {
        USER_SERVICE.stop(0);
        Files.deleteIfExists(PRIVATE_KEY);
    }

    @Test
    void loginIssuesAnRs256TokenThatTheJwksVerifies() throws Exception {
        JsonNode tokens = json(login("password123"));
        SignedJWT jwt = SignedJWT.parse(tokens.get("accessToken").asString());
        JWKSet jwks = JWKSet.parse(send("GET", "/.well-known/jwks.json", null, null).body());

        assertThat(jwks.getKeys()).allSatisfy(key -> assertThat(key.isPrivate()).isFalse());
        assertThat(jwt.getHeader().getAlgorithm().getName()).isEqualTo("RS256");
        assertThat(jwt.verify(new RSASSAVerifier(jwks.getKeyByKeyId(jwt.getHeader().getKeyID()).toRSAKey())))
                .isTrue();
        JWTClaimsSet claims = jwt.getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(USER_ID.toString());
        assertThat(claims.getIssuer()).isEqualTo("http://online-shopping/token-service");
        assertThat(claims.getAudience()).containsExactly("online-shopping-api");
        assertThat(claims.getStringListClaim("roles")).containsExactly("CUSTOMER");
        assertThat(claims.getStringListClaim("authorities")).containsExactly("profile:read");
        assertThat(Duration.between(claims.getIssueTime().toInstant(),
                claims.getExpirationTime().toInstant())).isEqualTo(Duration.ofMinutes(15));
        assertThat(claims.getExpirationTime()).isAfter(new Date());

        String refreshToken = tokens.get("refreshToken").asString();
        assertThat(jdbc.queryForList("select token_hash from refresh_tokens", String.class))
                .isNotEmpty()
                .doesNotContain(refreshToken)
                .allMatch(hash -> hash.matches("[0-9a-f]{64}"));
    }

    @Test
    void cleanupDeletesExpiredRefreshTokensAndFamiliesButKeepsActiveOnes() {
        Instant now = Instant.now();
        UUID expiredFamilyId = UUID.randomUUID();
        UUID activeFamilyId = UUID.randomUUID();
        String expiredHash = "e".repeat(64);
        String activeHash = "a".repeat(64);
        Timestamp expiredAt = Timestamp.from(now.minusSeconds(1));
        Timestamp createdBefore = Timestamp.from(now.minusSeconds(3600));
        Timestamp createdNow = Timestamp.from(now);
        Timestamp activeUntil = Timestamp.from(now.plusSeconds(3600));
        jdbc.update("insert into token_families (id, user_id, created_at, expires_at) values (?, ?, ?, ?)",
                expiredFamilyId, USER_ID, createdBefore, expiredAt);
        jdbc.update("insert into refresh_tokens (token_hash, family_id, created_at, expires_at) values (?, ?, ?, ?)",
                expiredHash, expiredFamilyId, createdBefore, expiredAt);
        jdbc.update("insert into token_families (id, user_id, created_at, expires_at) values (?, ?, ?, ?)",
                activeFamilyId, USER_ID, createdNow, activeUntil);
        jdbc.update("insert into refresh_tokens (token_hash, family_id, created_at, expires_at) values (?, ?, ?, ?)",
                activeHash, activeFamilyId, createdNow, activeUntil);

        cleanupTask.cleanupExpired();

        assertThat(jdbc.queryForObject("select count(*) from refresh_tokens where token_hash = ?", Integer.class,
                expiredHash)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from token_families where id = ?", Integer.class,
                expiredFamilyId)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from refresh_tokens where token_hash = ?", Integer.class,
                activeHash)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from token_families where id = ?", Integer.class,
                activeFamilyId)).isEqualTo(1);
    }

    @Test
    void rejectsWrongCredentials() throws Exception {
        HttpResponse<String> response = login("wrong-password");
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).contains("Invalid email or password");
    }

    @Test
    void reusingARotatedTokenRevokesTheWholeFamily() throws Exception {
        String first = json(login("password123")).get("refreshToken").asString();
        HttpResponse<String> rotated = refresh(first);
        assertThat(rotated.statusCode()).isEqualTo(200);
        String second = json(rotated).get("refreshToken").asString();
        assertThat(second).isNotEqualTo(first);

        assertThat(refresh(first).statusCode()).isEqualTo(401);
        assertThat(refresh(second).statusCode()).isEqualTo(401);
    }

    @Test
    void logoutRequiresTheOwnersAccessTokenAndRevokesTheRefreshToken() throws Exception {
        JsonNode tokens = json(login("password123"));
        String refreshToken = tokens.get("refreshToken").asString();
        String body = "{\"refreshToken\":\"" + refreshToken + "\"}";

        assertThat(send("POST", "/api/tokens/logout", body, null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/api/tokens/logout", body, tokens.get("accessToken").asString()).statusCode())
                .isEqualTo(204);
        assertThat(refresh(refreshToken).statusCode()).isEqualTo(401);
    }

    @Test
    void refreshForADisabledUserRevokesTheFamily() throws Exception {
        String refreshToken = json(login("password123")).get("refreshToken").asString();
        enabled = false;
        assertThat(refresh(refreshToken).statusCode()).isEqualTo(401);
        enabled = true;
        assertThat(refresh(refreshToken).statusCode()).isEqualTo(401);
    }

    @Test
    void anOutageReturns503WithoutConsumingTheRefreshToken() throws Exception {
        String refreshToken = json(login("password123")).get("refreshToken").asString();
        failing = true;
        int before = CALLS.get();
        assertThat(refresh(refreshToken).statusCode()).isEqualTo(503);
        assertThat(CALLS.get() - before).isEqualTo(2);

        failing = false;
        assertThat(refresh(refreshToken).statusCode()).isEqualTo(200);
    }

    @Test
    void openCircuitStopsCallingUserService() throws Exception {
        failing = true;
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(login("password123").statusCode()).isEqualTo(503);
        }
        assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int before = CALLS.get();
        assertThat(login("password123").statusCode()).isEqualTo(503);
        assertThat(CALLS.get()).isEqualTo(before);
    }

    private HttpResponse<String> login(String password) throws Exception {
        return send("POST", "/api/tokens/login",
                "{\"email\":\"user@example.com\",\"password\":\"" + password + "\"}", null);
    }

    private HttpResponse<String> refresh(String token) throws Exception {
        return send("POST", "/api/tokens/refresh", "{\"refreshToken\":\"" + token + "\"}", null);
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

    private static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }

    private static HttpServer startUserService() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal", exchange -> {
                CALLS.incrementAndGet();
                String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String identity = """
                        {"id":"%s","enabled":%s,"roles":["CUSTOMER"],"authorities":["profile:read"]}"""
                        .formatted(USER_ID, enabled);
                int status = 200;
                String response = identity;
                if (!SECRET.equals(exchange.getRequestHeaders().getFirst("X-Service-Credential"))) {
                    status = 401;
                } else if (failing) {
                    status = 500;
                } else if (exchange.getRequestURI().getPath().endsWith("/verify")) {
                    response = request.contains("\"password123\"")
                            ? "{\"valid\":true,\"user\":" + identity + "}"
                            : "{\"valid\":false,\"user\":null}";
                }
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static Path writePrivateKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            String pem = "-----BEGIN PRIVATE KEY-----\n"
                    + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                            .encodeToString(pair.getPrivate().getEncoded())
                    + "\n-----END PRIVATE KEY-----\n";
            return Files.writeString(Files.createTempFile("jwt-test", ".pem"), pem);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
