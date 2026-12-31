package com.onlineshopping.user;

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
        "spring.config.location=file:../config-repo/user-service.yml",
        "spring.application.name=user-service",
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "management.tracing.export.zipkin.enabled=false",
        "SERVICE_RATE_LIMIT=1000",
        "INTERNAL_SERVICE_SECRET=" + UserServiceApplicationTest.SECRET
})
class UserServiceApplicationTest {
    static final String SECRET = "test-only-internal-service-secret-value";
    private static final String PASSWORD = "correct horse battery";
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

    @AfterAll
    static void stopJwks() {
        JWKS.stop(0);
    }

    @Test
    void registrationAlwaysAssignsCustomerAndStoresABcryptHash() throws Exception {
        HttpResponse<String> response = send("POST", "/api/users/register", """
                {"email":"New.User@example.com","password":"%s","firstName":"New","lastName":"User",
                 "roles":["ADMIN"]}""".formatted(PASSWORD));

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(json(response).get("roles").toString()).isEqualTo("[\"CUSTOMER\"]");
        assertThat(json(response).get("authorities").toString()).isEqualTo("[\"profile:read\",\"profile:write\"]");
        assertThat(response.body()).doesNotContain(PASSWORD, "password");
        assertThat(jdbc.queryForObject("select password_hash from users where email = 'new.user@example.com'",
                String.class)).startsWith("$2");
        assertThat(register("new.user@EXAMPLE.com").statusCode()).isEqualTo(409);
    }

    @Test
    void rejectsInvalidRegistrationWithFieldErrors() throws Exception {
        HttpResponse<String> response = send("POST", "/api/users/register",
                "{\"email\":\"nope\",\"password\":\"short\",\"firstName\":\"\",\"lastName\":\"x\"}");
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(json(response).get("fields").has("email")).isTrue();
        assertThat(json(response).get("fields").has("password")).isTrue();
        assertThat(send("POST", "/api/users/register", "not json").statusCode()).isEqualTo(400);
        assertThat(send("POST", "/api/users/register", """
                {"email":"long@example.com","password":"%s","firstName":"a","lastName":"b"}"""
                .formatted("é".repeat(40))).statusCode()).isEqualTo(400);
    }

    @Test
    void profileRequiresATrustedTokenWithTheRightAuthority() throws Exception {
        String id = json(register("profile@example.com")).get("id").asString();
        String token = token(id, "online-shopping-api", "CUSTOMER", "profile:read", "profile:write");

        assertThat(send("GET", "/api/users/me", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/users/me", null, "Authorization",
                "Bearer " + token(id, "another-api", "CUSTOMER", "profile:read")).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/users/me", null, "Authorization",
                "Bearer " + token(id, "online-shopping-api", "CUSTOMER")).statusCode()).isEqualTo(403);
        assertThat(send("PUT", "/api/users/me", "{\"firstName\":\"Changed\",\"lastName\":\"Name\"}",
                "Authorization", "Bearer " + token).statusCode()).isEqualTo(200);
        assertThat(json(send("GET", "/api/users/me", null, "Authorization", "Bearer " + token))
                .get("firstName").asString()).isEqualTo("Changed");
    }

    @Test
    void onlyAdminsManageRoles() throws Exception {
        String id = json(register("promote@example.com")).get("id").asString();
        String path = "/api/users/admin/" + id + "/roles";
        String body = "{\"roles\":[\"CUSTOMER\",\"ADMIN\"]}";
        String customer = token(id, "online-shopping-api", "CUSTOMER", "profile:read", "profile:write");
        String admin = token(UUID.randomUUID().toString(), "online-shopping-api", "ADMIN", "user:read",
                "role:manage");

        assertThat(send("PUT", path, body, "Authorization", "Bearer " + customer).statusCode()).isEqualTo(403);
        HttpResponse<String> response = send("PUT", path, body, "Authorization", "Bearer " + admin);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).get("roles").toString()).isEqualTo("[\"ADMIN\",\"CUSTOMER\"]");
    }

    @Test
    void internalEndpointsAcceptOnlyTheServiceCredential() throws Exception {
        register("internal@example.com");
        String valid = "{\"email\":\"internal@example.com\",\"password\":\"" + PASSWORD + "\"}";
        String admin = token(UUID.randomUUID().toString(), "online-shopping-api", "ADMIN", "user:read");
        String path = "/internal/credentials/verify";

        assertThat(send("POST", path, valid).statusCode()).isEqualTo(401);
        assertThat(send("POST", path, valid, "X-Service-Credential", SECRET + "x").statusCode()).isEqualTo(401);
        assertThat(send("POST", path, valid, "Authorization", "Bearer " + admin).statusCode()).isEqualTo(401);

        JsonNode accepted = json(send("POST", path, valid, "X-Service-Credential", SECRET));
        assertThat(accepted.get("valid").asBoolean()).isTrue();
        String id = accepted.get("user").get("id").asString();
        assertThat(send("GET", "/internal/users/" + id, null, "X-Service-Credential", SECRET).statusCode())
                .isEqualTo(200);
        for (String wrong : List.of(valid.replace(PASSWORD, "wrong password"),
                valid.replace("internal@", "unknown@"))) {
            assertThat(json(send("POST", path, wrong, "X-Service-Credential", SECRET)).get("valid").asBoolean())
                    .isFalse();
        }
    }

    @Test
    void locksAccountsAfterRepeatedFailuresAndAllowsLoginAfterLockExpires() throws Exception {
        String email = "lockout@example.com";
        register(email);
        String path = "/internal/credentials/verify";
        String wrongPassword = "{\"email\":\"" + email + "\",\"password\":\"wrong password\"}";
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(json(send("POST", path, wrongPassword, "X-Service-Credential", SECRET))
                    .get("valid").asBoolean()).isFalse();
        }

        String correctPassword = "{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}";
        assertThat(json(send("POST", path, correctPassword, "X-Service-Credential", SECRET))
                .get("valid").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject(
                "select failed_login_attempts = 5 and locked_until > now() from users where email = ?",
                Boolean.class, email)).isTrue();

        jdbc.update("update users set locked_until = now() - interval '1 minute' where email = ?", email);
        assertThat(json(send("POST", path, correctPassword, "X-Service-Credential", SECRET))
                .get("valid").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject(
                "select failed_login_attempts = 0 and locked_until is null from users where email = ?",
                Boolean.class, email)).isTrue();
    }

    @Test
    void publishesApiDocumentationWithoutInternalEndpoints() throws Exception {
        HttpResponse<String> response = send("GET", "/v3/api-docs", null);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("/api/users/register").doesNotContain("/internal/");
    }

    private HttpResponse<String> register(String email) throws Exception {
        return send("POST", "/api/users/register", """
                {"email":"%s","password":"%s","firstName":"Test","lastName":"User"}""".formatted(email, PASSWORD));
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

    private static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }

    private static String token(String subject, String audience, String role, String... authorities)
            throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(subject)
                .issuer("http://online-shopping/token-service")
                .audience(audience)
                .claim("roles", List.of(role))
                .claim("authorities", List.of(authorities))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    private static RSAKey createKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("test-key").generate();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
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
            throw new IllegalStateException(exception);
        }
    }
}
