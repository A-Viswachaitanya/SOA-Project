package com.recurringflex.apigateway;

import com.recurringflex.apigateway.support.TestTokens;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Runs the real gateway (routes, filters, Spring Cloud LoadBalancer) against two stub
 * "user-service" instances. Each stub echoes the identity headers it received, so the
 * test can see exactly what the gateway forwards and which instance handled the call.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class GatewayIntegrationTest {

    private static final HttpServer INSTANCE_A = startStubInstance("instance-a");
    private static final HttpServer INSTANCE_B = startStubInstance("instance-b");

    @DynamicPropertySource
    static void registerStubInstances(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.user-service[0].uri",
                () -> "http://localhost:" + INSTANCE_A.getAddress().getPort());
        registry.add("spring.cloud.discovery.client.simple.instances.user-service[1].uri",
                () -> "http://localhost:" + INSTANCE_B.getAddress().getPort());
    }

    @AfterAll
    static void stopStubInstances() {
        INSTANCE_A.stop(0);
        INSTANCE_B.stop(0);
    }

    @Autowired
    private WebTestClient client;

    @Test
    @DisplayName("No token: 401 from the gateway, request never reaches a service")
    void rejectsMissingToken() {
        client.get().uri("/api/users/1").exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().doesNotExist("X-Instance-Id");
    }

    @Test
    @DisplayName("Valid token: routed to user-service with verified identity + internal secret; forged headers replaced")
    void forwardsVerifiedIdentity() {
        client.get().uri("/api/users/42")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.user(42))
                .header("X-User-Role", "ADMIN")
                .header("X-User-Id", "1")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userId").isEqualTo("42")
                .jsonPath("$.role").isEqualTo("USER")
                .jsonPath("$.username").isEqualTo("user42")
                .jsonPath("$.internalSecret").isEqualTo(TestTokens.INTERNAL_SECRET)
                .jsonPath("$.path").isEqualTo("/api/users/42");
    }

    @Test
    @DisplayName("Load balancing: repeated calls are spread across both user-service instances")
    void loadBalancesAcrossInstances() {
        String token = TestTokens.user(1);
        Set<String> instances = new HashSet<>();
        for (int i = 0; i < 6; i++) {
            instances.add(client.get().uri("/api/users/1")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .exchange()
                    .expectStatus().isOk()
                    .returnResult(String.class)
                    .getResponseHeaders().getFirst("X-Instance-Id"));
        }
        assertEquals(Set.of("instance-a", "instance-b"), instances);
    }

    @Test
    @DisplayName("USER token on an admin-only route: 403")
    void enforcesAdminRoutes() {
        client.post().uri("/api/plans")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.user(1))
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    @DisplayName("Expired token: 401")
    void rejectsExpiredToken() {
        String expired = TestTokens.build(TestTokens.SECRET, TestTokens.ISSUER, "1", "u", "USER",
                new java.util.Date(System.currentTimeMillis() - 10 * 60_000));
        client.get().uri("/api/users/1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired)
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    @DisplayName("Logout: forwarded to user-service, then the same access token is rejected")
    void logoutRevokesToken() {
        String token = TestTokens.user(9);

        client.post().uri("/api/users/logout")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange()
                .expectStatus().isOk();

        client.get().uri("/api/users/9")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.message").isEqualTo("Token has been revoked");
    }

    @Test
    @DisplayName("Public endpoint: forged identity headers are stripped before forwarding")
    void publicEndpointStripsForgedHeaders() {
        client.post().uri("/api/users/register")
                .header("X-User-Role", "ADMIN")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.role").isEqualTo("")
                .jsonPath("$.internalSecret").isEqualTo(TestTokens.INTERNAL_SECRET);
    }

    @Test
    @DisplayName("Login is rate limited per client IP (limit is 3 in the test profile)")
    void rateLimitsLogin() {
        for (int i = 0; i < 3; i++) {
            client.post().uri("/api/users/login").exchange().expectStatus().isOk();
        }
        client.post().uri("/api/users/login").exchange()
                .expectStatus().isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
                .expectHeader().exists("Retry-After");
    }

    // A minimal stand-in for a user-service instance
    private static HttpServer startStubInstance(String name) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                var headers = exchange.getRequestHeaders();
                String body = String.format(
                        "{\"userId\":\"%s\",\"role\":\"%s\",\"username\":\"%s\",\"internalSecret\":\"%s\",\"path\":\"%s\"}",
                        value(headers.get("X-User-Id")), value(headers.get("X-User-Role")),
                        value(headers.get("X-User-Name")), value(headers.get("X-Internal-Secret")),
                        exchange.getRequestURI().getPath());
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.getResponseHeaders().add("X-Instance-Id", name);
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String value(List<String> values) {
        return values == null || values.isEmpty() ? "" : String.join(",", values);
    }
}
