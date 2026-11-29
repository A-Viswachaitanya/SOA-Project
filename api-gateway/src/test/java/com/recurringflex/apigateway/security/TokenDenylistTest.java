package com.recurringflex.apigateway.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class TokenDenylistTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private final TokenDenylist denylist = new TokenDenylist(Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("A revoked token stays revoked until it expires")
    void revokedUntilExpiry() {
        denylist.revoke("jti-1", NOW.plusSeconds(60).toEpochMilli());

        assertTrue(denylist.isRevoked("jti-1"));
        assertFalse(denylist.isRevoked("jti-2"));
    }

    @Test
    @DisplayName("Entries for already-expired tokens are dropped")
    void expiredEntriesDropped() {
        denylist.revoke("old", NOW.minusSeconds(1).toEpochMilli());

        assertFalse(denylist.isRevoked("old"));
        assertEquals(0, denylist.size());
    }

    @Test
    @DisplayName("Tokens without a jti are ignored")
    void nullJti() {
        denylist.revoke(null, NOW.plusSeconds(60).toEpochMilli());

        assertFalse(denylist.isRevoked(null));
        assertEquals(0, denylist.size());
    }
}
