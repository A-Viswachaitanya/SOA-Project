package com.recurringflex.apigateway.filter;

import com.recurringflex.apigateway.security.TokenDenylist;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Component
public class JwtAuthenticationFilter implements GlobalFilter, Ordered {

    // Identity headers set by this filter. Clients must never be able to supply them.
    private static final List<String> IDENTITY_HEADERS = List.of("X-User-Id", "X-User-Role", "X-User-Name");
    private static final String INTERNAL_SECRET_HEADER = "X-Internal-Secret";
    private static final String LOGOUT_PATH = "/api/users/logout";
    private static final long CLOCK_SKEW_SECONDS = 30;
    // HS256 needs a key of at least 256 bits
    static final int MIN_SECRET_BYTES = 32;

    // Public endpoints that don't require authentication (matched as path prefixes on "/" boundaries)
    private static final List<String> OPEN_ENDPOINTS = List.of(
            "/api/users/register",
            "/api/users/login",
            "/api/users/refresh",
            "/swagger-ui",
            "/swagger-ui.html",
            "/v3/api-docs",
            "/fallback"
    );

    // Path prefix + method combinations restricted to the ADMIN role
    private static final List<RestrictedEndpoint> ADMIN_ENDPOINTS = List.of(
            new RestrictedEndpoint("/api/plans", HttpMethod.POST),
            new RestrictedEndpoint("/api/plans", HttpMethod.PUT),
            new RestrictedEndpoint("/api/plans", HttpMethod.DELETE),
            new RestrictedEndpoint("/api/payments", HttpMethod.POST),
            new RestrictedEndpoint("/api/payments", HttpMethod.PUT),
            new RestrictedEndpoint("/api/payments", HttpMethod.DELETE)
    );

    private final SecretKey signingKey;
    private final String issuer;
    // Proves to downstream services that the request came through the gateway
    private final String internalSecret;
    private final TokenDenylist denylist;

    public JwtAuthenticationFilter(@Value("${jwt.secret}") String secret,
                                   @Value("${jwt.issuer}") String issuer,
                                   @Value("${internal.secret}") String internalSecret,
                                   TokenDenylist denylist) {
        byte[] secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("jwt.secret (JWT_SECRET) must be at least " + MIN_SECRET_BYTES
                    + " bytes for HS256; got " + secretBytes.length);
        }
        if (internalSecret == null || internalSecret.isBlank()) {
            throw new IllegalStateException("internal.secret (INTERNAL_SECRET) must be set");
        }
        this.signingKey = Keys.hmacShaKeyFor(secretBytes);
        this.issuer = issuer;
        this.internalSecret = internalSecret;
        this.denylist = denylist;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();

        // Skip authentication for open endpoints, but still strip any forged identity headers
        if (isOpenEndpoint(path)) {
            ServerHttpRequest sanitized = request.mutate()
                    .headers(headers -> {
                        IDENTITY_HEADERS.forEach(headers::remove);
                        headers.set(INTERNAL_SECRET_HEADER, internalSecret);
                    })
                    .build();
            return chain.filter(exchange.mutate().request(sanitized).build());
        }

        String authHeader = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authHeader == null) {
            return onError(exchange, "Missing Authorization header", HttpStatus.UNAUTHORIZED);
        }
        if (!authHeader.startsWith("Bearer ")) {
            return onError(exchange, "Invalid Authorization header format", HttpStatus.UNAUTHORIZED);
        }

        Claims claims;
        try {
            claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .requireIssuer(issuer)
                    .clockSkewSeconds(CLOCK_SKEW_SECONDS)
                    .build()
                    .parseSignedClaims(authHeader.substring(7).trim())
                    .getPayload();
        } catch (JwtException | IllegalArgumentException e) {
            return onError(exchange, "Invalid or expired JWT token", HttpStatus.UNAUTHORIZED);
        }

        // A token without an expiry or subject would be valid forever / for nobody
        String userId = claims.getSubject();
        if (claims.getExpiration() == null || userId == null || userId.isBlank()) {
            return onError(exchange, "Invalid or expired JWT token", HttpStatus.UNAUTHORIZED);
        }

        String jti = claims.getId();
        if (denylist.isRevoked(jti)) {
            return onError(exchange, "Token has been revoked", HttpStatus.UNAUTHORIZED);
        }

        String username = claims.get("username", String.class);
        if (username == null) {
            username = userId;
        }
        String role = claims.get("role", String.class);
        if (role == null) {
            role = "USER";
        }

        // Role-based access control check
        if (!isAuthorized(path, request.getMethod(), role)) {
            return onError(exchange, "Access denied. Insufficient privileges.", HttpStatus.FORBIDDEN);
        }

        // Logout: the user service revokes the refresh tokens; the gateway revokes this access token
        if (HttpMethod.POST.equals(request.getMethod()) && LOGOUT_PATH.equals(path)) {
            denylist.revoke(jti, claims.getExpiration().getTime());
        }

        // Add user info to headers for downstream services
        String finalUsername = username;
        String finalRole = role;
        ServerHttpRequest modifiedRequest = request.mutate()
                .headers(headers -> {
                    IDENTITY_HEADERS.forEach(headers::remove);
                    headers.set(INTERNAL_SECRET_HEADER, internalSecret);
                    headers.set("X-User-Id", userId);
                    headers.set("X-User-Role", finalRole);
                    headers.set("X-User-Name", finalUsername);
                })
                .build();

        return chain.filter(exchange.mutate().request(modifiedRequest).build());
    }

    // "/api/plans" matches "/api/plans" and "/api/plans/1", but not "/api/plansX"
    static boolean matchesPrefix(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    private boolean isOpenEndpoint(String path) {
        return OPEN_ENDPOINTS.stream().anyMatch(prefix -> matchesPrefix(path, prefix));
    }

    private boolean isAuthorized(String path, HttpMethod method, String role) {
        for (RestrictedEndpoint endpoint : ADMIN_ENDPOINTS) {
            if (endpoint.method().equals(method) && matchesPrefix(path, endpoint.pathPrefix())) {
                return "ADMIN".equalsIgnoreCase(role);
            }
        }
        // All other endpoints are accessible to any authenticated user
        return true;
    }

    private Mono<Void> onError(ServerWebExchange exchange, String message, HttpStatus status) {
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if (status == HttpStatus.UNAUTHORIZED) {
            exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        String body = String.format("{\"timestamp\":%d,\"status\":%d,\"error\":\"%s\",\"message\":\"%s\",\"path\":\"%s\"}",
                System.currentTimeMillis(),
                status.value(),
                status.getReasonPhrase(),
                message,
                exchange.getRequest().getURI().getPath().replace("\"", ""));
        return exchange.getResponse().writeWith(
                Mono.just(exchange.getResponse().bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8))));
    }

    @Override
    public int getOrder() {
        return -1;
    }

    private record RestrictedEndpoint(String pathPrefix, HttpMethod method) {}
}
