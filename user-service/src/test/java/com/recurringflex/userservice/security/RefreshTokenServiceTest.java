package com.recurringflex.userservice.security;

import com.recurringflex.userservice.entity.RefreshToken;
import com.recurringflex.userservice.exception.InvalidCredentialsException;
import com.recurringflex.userservice.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    @Mock
    private RefreshTokenRepository repository;

    private RefreshTokenService service;

    @BeforeEach
    void setUp() {
        service = new RefreshTokenService(repository, Duration.ofDays(7), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private RefreshToken stored(String raw, boolean revoked, Instant expiresAt) {
        RefreshToken token = new RefreshToken(RefreshTokenService.hash(raw), 5L, NOW.minusSeconds(60), expiresAt);
        token.setId(77L);
        token.setRevoked(revoked);
        return token;
    }

    @Test
    @DisplayName("Issue: returns a random token and stores only its SHA-256 hash, valid for 7 days")
    void issueStoresHashOnly() {
        String raw = service.issue(5L);

        ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(repository).save(captor.capture());
        RefreshToken saved = captor.getValue();

        assertTrue(raw.length() >= 43, "256 random bits, base64url-encoded");
        assertNotEquals(raw, saved.getTokenHash());
        assertEquals(RefreshTokenService.hash(raw), saved.getTokenHash());
        assertEquals(64, saved.getTokenHash().length());
        assertEquals(5L, saved.getUserId());
        assertEquals(NOW.plus(Duration.ofDays(7)), saved.getExpiresAt());
        assertFalse(saved.isRevoked());
    }

    @Test
    @DisplayName("Issue: every token is different")
    void issueIsRandom() {
        assertNotEquals(service.issue(5L), service.issue(5L));
    }

    @Test
    @DisplayName("Consume: a valid token returns its user and is revoked (single use)")
    void consumeValid() {
        when(repository.findByTokenHash(RefreshTokenService.hash("raw"))).thenReturn(Optional.of(stored("raw", false, NOW.plusSeconds(3600))));
        when(repository.revokeIfActive(77L)).thenReturn(1);

        assertEquals(5L, service.consume("raw"));
        verify(repository).revokeIfActive(77L);
        verify(repository, never()).revokeAllForUser(any());
    }

    @Test
    @DisplayName("Consume: unknown token is rejected")
    void consumeUnknown() {
        when(repository.findByTokenHash(any())).thenReturn(Optional.empty());

        InvalidCredentialsException ex = assertThrows(InvalidCredentialsException.class, () -> service.consume("nope"));
        assertEquals(RefreshTokenService.INVALID_REFRESH_TOKEN, ex.getMessage());
    }

    @Test
    @DisplayName("Consume: blank token is rejected without a database lookup")
    void consumeBlank() {
        assertThrows(InvalidCredentialsException.class, () -> service.consume(" "));
        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("Consume: expired token is rejected")
    void consumeExpired() {
        when(repository.findByTokenHash(any())).thenReturn(Optional.of(stored("raw", false, NOW)));

        assertThrows(InvalidCredentialsException.class, () -> service.consume("raw"));
        verify(repository, never()).revokeIfActive(any());
    }

    @Test
    @DisplayName("Consume: reusing an already-used token revokes every session of that user")
    void consumeReusedRevokesAll() {
        when(repository.findByTokenHash(any())).thenReturn(Optional.of(stored("raw", true, NOW.plusSeconds(3600))));

        assertThrows(InvalidCredentialsException.class, () -> service.consume("raw"));
        verify(repository).revokeAllForUser(5L);
    }

    @Test
    @DisplayName("Consume: losing a race with a concurrent refresh counts as reuse")
    void consumeConcurrentUse() {
        when(repository.findByTokenHash(any())).thenReturn(Optional.of(stored("raw", false, NOW.plusSeconds(3600))));
        when(repository.revokeIfActive(77L)).thenReturn(0);

        assertThrows(InvalidCredentialsException.class, () -> service.consume("raw"));
        verify(repository).revokeAllForUser(5L);
    }

    @Test
    @DisplayName("Revoke all: delegates to the repository")
    void revokeAll() {
        service.revokeAll(5L);
        verify(repository).revokeAllForUser(5L);
    }

    @Test
    @DisplayName("Cleanup: deletes tokens that expired before now")
    void deleteExpired() {
        service.deleteExpired();
        verify(repository).deleteExpiredBefore(NOW);
    }

    @Test
    @DisplayName("Consume is annotated so revocations commit even when it throws")
    void consumeDoesNotRollBackRevocations() throws NoSuchMethodException {
        var tx = RefreshTokenService.class.getMethod("consume", String.class)
                .getAnnotation(org.springframework.transaction.annotation.Transactional.class);
        assertArrayEquals(new Class<?>[]{InvalidCredentialsException.class}, tx.noRollbackFor());
    }
}
