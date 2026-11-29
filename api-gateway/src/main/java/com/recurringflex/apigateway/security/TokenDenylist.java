package com.recurringflex.apigateway.security;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Access tokens revoked by logout, keyed by their "jti" claim.
 *
 * Every request passes through the gateway, so it can reject a logged-out token before its
 * expiry. Each entry is dropped once the token would have expired anyway, which keeps the
 * map small. In-memory is enough for a single gateway instance; several gateway instances
 * would share this through Redis instead.
 */
@Component
public class TokenDenylist {

    private static final int PURGE_THRESHOLD = 1_000;

    private final Map<String, Long> revoked = new ConcurrentHashMap<>();
    private final Clock clock;

    public TokenDenylist() {
        this(Clock.systemUTC());
    }

    public TokenDenylist(Clock clock) {
        this.clock = clock;
    }

    public void revoke(String jti, long expiresAtEpochMillis) {
        if (jti == null) {
            return;
        }
        if (revoked.size() >= PURGE_THRESHOLD) {
            purgeExpired();
        }
        revoked.put(jti, expiresAtEpochMillis);
    }

    public boolean isRevoked(String jti) {
        if (jti == null) {
            return false;
        }
        Long expiresAt = revoked.get(jti);
        if (expiresAt == null) {
            return false;
        }
        if (expiresAt <= clock.millis()) {
            revoked.remove(jti);
            return false;
        }
        return true;
    }

    int size() {
        return revoked.size();
    }

    private void purgeExpired() {
        long now = clock.millis();
        revoked.values().removeIf(expiresAt -> expiresAt <= now);
    }
}
