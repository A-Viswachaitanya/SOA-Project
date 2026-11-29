package com.recurringflex.apigateway.support;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;

/** Builds JWTs shaped like the ones user-service issues. */
public final class TestTokens {

    public static final String SECRET = "test-jwt-secret-0123456789-abcdefghijklmnop";
    public static final String ISSUER = "recurringflex-user-service";
    public static final String INTERNAL_SECRET = "test-internal-secret";

    private TestTokens() {}

    public static String user(long id) {
        return valid(String.valueOf(id), "user" + id, "USER");
    }

    public static String admin(long id) {
        return valid(String.valueOf(id), "admin" + id, "ADMIN");
    }

    public static String valid(String subject, String username, String role) {
        return build(SECRET, ISSUER, subject, username, role, new Date(System.currentTimeMillis() + 15 * 60_000));
    }

    public static String build(String secret, String issuer, String subject, String username, String role, Date expiry) {
        var builder = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(subject)
                .issuer(issuer)
                .claim("username", username)
                .claim("role", role)
                .issuedAt(new Date())
                .signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)));
        if (expiry != null) {
            builder.expiration(expiry);
        }
        return builder.compact();
    }
}
