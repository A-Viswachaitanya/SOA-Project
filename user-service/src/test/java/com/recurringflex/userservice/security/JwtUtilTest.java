package com.recurringflex.userservice.security;

import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JwtUtilTest {

    private static final String SECRET = "test-jwt-secret-0123456789-abcdefghijklmnop";
    private static final String ISSUER = "recurringflex-user-service";

    private final JwtUtil jwtUtil = new JwtUtil(SECRET, 900_000, ISSUER);

    @Test
    @DisplayName("Token carries subject, username, role, issuer, a unique id and a 15-minute expiry")
    void tokenClaims() {
        Claims claims = jwtUtil.extractClaims(jwtUtil.generateToken("42", "alice", "USER"));

        assertEquals("42", claims.getSubject());
        assertEquals("alice", claims.get("username", String.class));
        assertEquals("USER", claims.get("role", String.class));
        assertEquals(ISSUER, claims.getIssuer());
        assertNotNull(claims.getId());
        long lifetimeMs = claims.getExpiration().getTime() - claims.getIssuedAt().getTime();
        assertEquals(900_000, lifetimeMs);
        assertEquals(900, jwtUtil.getExpirationSeconds());
    }

    @Test
    @DisplayName("Every token gets a different jti, so each one can be revoked on its own")
    void uniqueJti() {
        String a = jwtUtil.generateToken("42", "alice", "USER");
        String b = jwtUtil.generateToken("42", "alice", "USER");
        assertNotEquals(jwtUtil.extractClaims(a).getId(), jwtUtil.extractClaims(b).getId());
    }

    @Test
    @DisplayName("Tampered token is invalid")
    void tamperedTokenInvalid() {
        String token = jwtUtil.generateToken("42", "alice", "USER");
        String tampered = token.substring(0, token.length() - 4) + (token.endsWith("AAAA") ? "BBBB" : "AAAA");
        assertFalse(jwtUtil.isTokenValid(tampered));
    }

    @Test
    @DisplayName("Token signed with another key is invalid")
    void otherKeyInvalid() {
        JwtUtil other = new JwtUtil("a-completely-different-secret-of-32+bytes", 900_000, ISSUER);
        assertFalse(jwtUtil.isTokenValid(other.generateToken("42", "alice", "ADMIN")));
    }

    @Test
    @DisplayName("Token from another issuer is invalid")
    void otherIssuerInvalid() {
        JwtUtil other = new JwtUtil(SECRET, 900_000, "someone-else");
        assertFalse(jwtUtil.isTokenValid(other.generateToken("42", "alice", "ADMIN")));
    }

    @Test
    @DisplayName("Expired token is invalid")
    void expiredInvalid() throws InterruptedException {
        JwtUtil shortLived = new JwtUtil(SECRET, 1, ISSUER);
        String token = shortLived.generateToken("42", "alice", "USER");
        Thread.sleep(1100); // expiry has second precision
        assertFalse(jwtUtil.isTokenValid(token));
    }

    @Test
    @DisplayName("Startup fails with a secret shorter than 256 bits")
    void shortSecretRejected() {
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> new JwtUtil("short", 900_000, ISSUER));
        assertTrue(ex.getMessage().contains("JWT_SECRET"));
    }
}
