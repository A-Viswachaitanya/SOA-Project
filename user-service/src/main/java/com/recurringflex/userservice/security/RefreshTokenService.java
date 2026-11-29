package com.recurringflex.userservice.security;

import com.recurringflex.userservice.entity.RefreshToken;
import com.recurringflex.userservice.exception.InvalidCredentialsException;
import com.recurringflex.userservice.repository.RefreshTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Opaque, single-use refresh tokens with rotation and reuse detection.
 *
 * - The client gets 256 random bits; the database stores only their SHA-256 hash.
 * - Each refresh revokes the presented token and issues a new one (rotation).
 * - Presenting an already-used token means it was copied, so every session of that
 *   user is revoked and they must log in again (reuse detection).
 */
@Service
public class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);
    public static final String INVALID_REFRESH_TOKEN = "Invalid or expired refresh token";

    private final RefreshTokenRepository repository;
    private final Duration validity;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public RefreshTokenService(RefreshTokenRepository repository,
                               @Value("${jwt.refresh-expiration-days}") long validityDays) {
        this(repository, Duration.ofDays(validityDays), Clock.systemUTC());
    }

    RefreshTokenService(RefreshTokenRepository repository, Duration validity, Clock clock) {
        this.repository = repository;
        this.validity = validity;
        this.clock = clock;
    }

    /** Creates a refresh token for the user and returns the raw value (shown to the client once). */
    @Transactional
    public String issue(Long userId) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant now = clock.instant();
        repository.save(new RefreshToken(hash(raw), userId, now, now.plus(validity)));
        return raw;
    }

    /**
     * Validates and consumes a refresh token, returning the user it belongs to.
     * Revocations made here are committed even though the method then throws.
     */
    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public Long consume(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new InvalidCredentialsException(INVALID_REFRESH_TOKEN);
        }
        RefreshToken token = repository.findByTokenHash(hash(rawToken))
                .orElseThrow(() -> new InvalidCredentialsException(INVALID_REFRESH_TOKEN));

        if (token.isRevoked()) {
            revokeAfterReuse(token.getUserId());
            throw new InvalidCredentialsException(INVALID_REFRESH_TOKEN);
        }
        if (!token.getExpiresAt().isAfter(clock.instant())) {
            throw new InvalidCredentialsException(INVALID_REFRESH_TOKEN);
        }
        // Lost a race with a concurrent refresh using the same token: treat as reuse
        if (repository.revokeIfActive(token.getId()) == 0) {
            revokeAfterReuse(token.getUserId());
            throw new InvalidCredentialsException(INVALID_REFRESH_TOKEN);
        }
        return token.getUserId();
    }

    /** Signs the user out everywhere: logout, password or role change, account deletion. */
    @Transactional
    public void revokeAll(Long userId) {
        repository.revokeAllForUser(userId);
    }

    // Safe on every instance: deleting already-expired rows is idempotent
    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT1H")
    @Transactional
    public void deleteExpired() {
        int deleted = repository.deleteExpiredBefore(clock.instant());
        if (deleted > 0) {
            log.info("Deleted {} expired refresh tokens", deleted);
        }
    }

    private void revokeAfterReuse(Long userId) {
        log.warn("Refresh token reuse detected for user {}; revoking all of their sessions", userId);
        repository.revokeAllForUser(userId);
    }

    static String hash(String rawToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
