package com.recurringflex.apigateway.filter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AuthRateLimitFilterTest {

    private static final int MAX = 3;
    private static final long WINDOW_SECONDS = 60;

    private MutableClock clock;
    private AuthRateLimitFilter filter;
    private AtomicInteger forwarded;
    private GatewayFilterChain chain;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        filter = new AuthRateLimitFilter(MAX, WINDOW_SECONDS, clock);
        forwarded = new AtomicInteger();
        chain = exchange -> {
            forwarded.incrementAndGet();
            return Mono.empty();
        };
    }

    private MockServerWebExchange post(String path, String ip) {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post(path)
                .remoteAddress(new InetSocketAddress(ip, 40000)).build());
        filter.filter(exchange, chain).block();
        return exchange;
    }

    @Test
    @DisplayName("Allows up to the limit, then answers 429 with Retry-After")
    void blocksAfterLimit() {
        for (int i = 0; i < MAX; i++) {
            assertNull(post("/api/users/login", "10.0.0.1").getResponse().getStatusCode());
        }
        MockServerWebExchange blocked = post("/api/users/login", "10.0.0.1");

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, blocked.getResponse().getStatusCode());
        assertEquals("60", blocked.getResponse().getHeaders().getFirst("Retry-After"));
        assertEquals(MAX, forwarded.get());
    }

    @Test
    @DisplayName("A new window starts once the old one has passed")
    void resetsAfterWindow() {
        for (int i = 0; i <= MAX; i++) {
            post("/api/users/login", "10.0.0.1");
        }
        clock.advanceSeconds(WINDOW_SECONDS);

        assertNull(post("/api/users/login", "10.0.0.1").getResponse().getStatusCode());
    }

    @Test
    @DisplayName("Retry-After counts down within the window")
    void retryAfterCountsDown() {
        for (int i = 0; i < MAX; i++) {
            post("/api/users/login", "10.0.0.1");
        }
        clock.advanceSeconds(45);

        assertEquals("15", post("/api/users/login", "10.0.0.1").getResponse().getHeaders().getFirst("Retry-After"));
    }

    @Test
    @DisplayName("Each client IP has its own limit")
    void limitsArePerIp() {
        for (int i = 0; i <= MAX; i++) {
            post("/api/users/login", "10.0.0.1");
        }
        assertNull(post("/api/users/login", "10.0.0.2").getResponse().getStatusCode());
    }

    @Test
    @DisplayName("Register and refresh are limited too, each with its own counter")
    void otherAuthEndpointsLimited() {
        for (int i = 0; i < MAX; i++) {
            post("/api/users/register", "10.0.0.1");
        }
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, post("/api/users/register", "10.0.0.1").getResponse().getStatusCode());
        assertNull(post("/api/users/refresh", "10.0.0.1").getResponse().getStatusCode());
    }

    @Test
    @DisplayName("Other endpoints and other methods are never limited")
    void otherRequestsNotLimited() {
        for (int i = 0; i < MAX * 3; i++) {
            post("/api/subscriptions/subscribe", "10.0.0.1");
            MockServerWebExchange get = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/login")
                    .remoteAddress(new InetSocketAddress("10.0.0.1", 40000)).build());
            filter.filter(get, chain).block();
        }
        assertEquals(MAX * 6, forwarded.get());
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advanceSeconds(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
