package com.recurringflex.apigateway.filter;

import com.recurringflex.apigateway.security.TokenDenylist;
import com.recurringflex.apigateway.support.TestTokens;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;

import static com.recurringflex.apigateway.support.TestTokens.INTERNAL_SECRET;
import static com.recurringflex.apigateway.support.TestTokens.ISSUER;
import static com.recurringflex.apigateway.support.TestTokens.SECRET;
import static org.junit.jupiter.api.Assertions.*;

class JwtAuthenticationFilterTest {

    private JwtAuthenticationFilter filter;
    private AtomicReference<ServerWebExchange> forwarded;
    private GatewayFilterChain chain;

    @BeforeEach
    void setUp() {
        filter = new JwtAuthenticationFilter(SECRET, ISSUER, INTERNAL_SECRET, new TokenDenylist());
        forwarded = new AtomicReference<>();
        chain = exchange -> {
            forwarded.set(exchange);
            return Mono.empty();
        };
    }

    private MockServerWebExchange run(MockServerHttpRequest request) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        filter.filter(exchange, chain).block();
        return exchange;
    }

    private static MockServerHttpRequest.BaseBuilder<?> bearer(MockServerHttpRequest.BaseBuilder<?> builder, String token) {
        return builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }

    private HttpHeaders forwardedHeaders() {
        assertNotNull(forwarded.get(), "request should have been forwarded");
        return forwarded.get().getRequest().getHeaders();
    }

    private void assertRejected(MockServerWebExchange exchange, HttpStatus status) {
        assertEquals(status, exchange.getResponse().getStatusCode());
        assertNull(forwarded.get(), "request must not reach the downstream service");
    }

    // ---- public endpoints ----

    @Test
    @DisplayName("Public endpoint: forwarded without a token, forged identity headers stripped, internal secret added")
    void openEndpointStripsForgedHeaders() {
        run(MockServerHttpRequest.post("/api/users/login")
                .header("X-User-Id", "1")
                .header("X-User-Role", "ADMIN")
                .header("X-Internal-Secret", "guessed")
                .build());

        HttpHeaders headers = forwardedHeaders();
        assertNull(headers.getFirst("X-User-Id"));
        assertNull(headers.getFirst("X-User-Role"));
        assertEquals(INTERNAL_SECRET, headers.getFirst("X-Internal-Secret"));
        assertEquals(1, headers.get("X-Internal-Secret").size());
    }

    @Test
    @DisplayName("Refresh endpoint is public (the access token may already be expired)")
    void refreshIsPublic() {
        run(MockServerHttpRequest.post("/api/users/refresh").build());
        assertNotNull(forwarded.get());
    }

    @Test
    @DisplayName("Public prefix only matches on a path boundary: /api/users/login-admin still needs a token")
    void openEndpointPrefixRespectsBoundary() {
        assertRejected(run(MockServerHttpRequest.get("/api/users/login-admin").build()), HttpStatus.UNAUTHORIZED);
    }

    // ---- missing / malformed / invalid tokens ----

    @Test
    @DisplayName("Missing Authorization header: 401 with WWW-Authenticate")
    void missingHeader() {
        MockServerWebExchange exchange = run(MockServerHttpRequest.get("/api/users/1").build());
        assertRejected(exchange, HttpStatus.UNAUTHORIZED);
        assertEquals("Bearer", exchange.getResponse().getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE));
    }

    @Test
    @DisplayName("Non-Bearer Authorization header: 401")
    void nonBearerHeader() {
        assertRejected(run(MockServerHttpRequest.get("/api/users/1")
                .header(HttpHeaders.AUTHORIZATION, "Basic YWRtaW46cGFzc3dvcmQ=").build()), HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Garbage token: 401")
    void garbageToken() {
        assertRejected(run(bearer(MockServerHttpRequest.get("/api/users/1"), "not.a.jwt").build()), HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Token with a modified payload (signature mismatch): 401")
    void tamperedToken() {
        String[] parts = TestTokens.user(1).split("\\.");
        String forgedPayload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"sub\":\"1\",\"role\":\"ADMIN\",\"iss\":\"recurringflex-user-service\",\"exp\":9999999999}".getBytes());
        String tampered = parts[0] + "." + forgedPayload + "." + parts[2];

        assertRejected(run(bearer(MockServerHttpRequest.post("/api/plans"), tampered).build()), HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Token signed with a different secret: 401")
    void wrongSecret() {
        String token = TestTokens.build("another-secret-that-is-also-32-bytes-long!!", ISSUER, "1", "u", "USER",
                new Date(System.currentTimeMillis() + 60_000));
        assertRejected(run(bearer(MockServerHttpRequest.get("/api/users/1"), token).build()), HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Token from a different issuer: 401")
    void wrongIssuer() {
        String token = TestTokens.build(SECRET, "someone-else", "1", "u", "USER",
                new Date(System.currentTimeMillis() + 60_000));
        assertRejected(run(bearer(MockServerHttpRequest.get("/api/users/1"), token).build()), HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Expired token: 401")
    void expiredToken() {
        String token = TestTokens.build(SECRET, ISSUER, "1", "u", "USER",
                new Date(System.currentTimeMillis() - 5 * 60_000));
        assertRejected(run(bearer(MockServerHttpRequest.get("/api/users/1"), token).build()), HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Token without an expiry: 401 (would otherwise be valid forever)")
    void tokenWithoutExpiry() {
        String token = TestTokens.build(SECRET, ISSUER, "1", "u", "USER", null);
        assertRejected(run(bearer(MockServerHttpRequest.get("/api/users/1"), token).build()), HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Unsigned token (alg: none): 401")
    void unsignedToken() {
        String token = Jwts.builder().subject("1").issuer(ISSUER).claim("role", "ADMIN")
                .expiration(new Date(System.currentTimeMillis() + 60_000)).compact();
        assertRejected(run(bearer(MockServerHttpRequest.post("/api/plans"), token).build()), HttpStatus.UNAUTHORIZED);
    }

    // ---- valid tokens and role checks ----

    @Test
    @DisplayName("Valid token: identity headers come from the token, not from the client")
    void validTokenForwardsVerifiedIdentity() {
        run(bearer(MockServerHttpRequest.get("/api/users/7"), TestTokens.user(7))
                .header("X-User-Id", "1")
                .header("X-User-Role", "ADMIN")
                .build());

        HttpHeaders headers = forwardedHeaders();
        assertEquals("7", headers.getFirst("X-User-Id"));
        assertEquals("USER", headers.getFirst("X-User-Role"));
        assertEquals("user7", headers.getFirst("X-User-Name"));
        assertEquals(1, headers.get("X-User-Role").size());
        assertEquals(INTERNAL_SECRET, headers.getFirst("X-Internal-Secret"));
    }

    @Test
    @DisplayName("USER calling an admin-only route: 403")
    void userOnAdminRoute() {
        assertRejected(run(bearer(MockServerHttpRequest.post("/api/plans"), TestTokens.user(1)).build()), HttpStatus.FORBIDDEN);
        assertRejected(run(bearer(MockServerHttpRequest.delete("/api/payments/3"), TestTokens.user(1)).build()), HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("ADMIN calling an admin-only route: forwarded")
    void adminOnAdminRoute() {
        run(bearer(MockServerHttpRequest.put("/api/plans/1"), TestTokens.admin(99)).build());
        assertEquals("ADMIN", forwardedHeaders().getFirst("X-User-Role"));
    }

    @Test
    @DisplayName("USER reading plans (GET is not admin-only): forwarded")
    void userCanReadPlans() {
        run(bearer(MockServerHttpRequest.get("/api/plans"), TestTokens.user(1)).build());
        assertNotNull(forwarded.get());
    }

    @Test
    @DisplayName("Path prefix matching stops at '/' boundaries")
    void prefixMatching() {
        assertTrue(JwtAuthenticationFilter.matchesPrefix("/api/plans", "/api/plans"));
        assertTrue(JwtAuthenticationFilter.matchesPrefix("/api/plans/5", "/api/plans"));
        assertFalse(JwtAuthenticationFilter.matchesPrefix("/api/plansX", "/api/plans"));
        assertFalse(JwtAuthenticationFilter.matchesPrefix("/api/plan", "/api/plans"));
    }

    // ---- logout / revocation ----

    @Test
    @DisplayName("Logout: the request is forwarded, then the same access token is rejected")
    void logoutRevokesAccessToken() {
        String token = TestTokens.user(5);

        run(bearer(MockServerHttpRequest.post("/api/users/logout"), token).build());
        assertNotNull(forwarded.get(), "logout itself must reach user-service");

        forwarded.set(null);
        MockServerWebExchange after = run(bearer(MockServerHttpRequest.get("/api/users/5"), token).build());
        assertRejected(after, HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Logout of one token does not affect the user's other tokens")
    void logoutOnlyRevokesThatToken() {
        run(bearer(MockServerHttpRequest.post("/api/users/logout"), TestTokens.user(5)).build());

        forwarded.set(null);
        run(bearer(MockServerHttpRequest.get("/api/users/5"), TestTokens.user(5)).build());
        assertNotNull(forwarded.get());
    }

    // ---- configuration ----

    @Test
    @DisplayName("Startup fails with a JWT secret shorter than 256 bits")
    void rejectsShortSecret() {
        assertThrows(IllegalStateException.class,
                () -> new JwtAuthenticationFilter("too-short", ISSUER, INTERNAL_SECRET, new TokenDenylist()));
    }

    @Test
    @DisplayName("Startup fails without an internal secret")
    void rejectsBlankInternalSecret() {
        assertThrows(IllegalStateException.class,
                () -> new JwtAuthenticationFilter(SECRET, ISSUER, " ", new TokenDenylist()));
    }
}
