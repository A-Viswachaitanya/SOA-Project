package com.recurringflex.apigateway.filter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Limits login, registration and token refresh attempts per client IP, to slow down
 * password guessing and credential stuffing. Fixed window: at most maxRequests per
 * window; further attempts get HTTP 429 with a Retry-After header.
 *
 * The client IP is the TCP peer address. X-Forwarded-For is ignored because a client
 * can set it to anything and would get a fresh limit on every request.
 */
@Component
public class AuthRateLimitFilter implements GlobalFilter, Ordered {

    static final List<String> LIMITED_PATHS = List.of(
            "/api/users/login",
            "/api/users/register",
            "/api/users/refresh"
    );

    private static final int PURGE_THRESHOLD = 10_000;

    private final int maxRequests;
    private final long windowMillis;
    private final Clock clock;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    @Autowired
    public AuthRateLimitFilter(@Value("${security.rate-limit.auth.max-requests:10}") int maxRequests,
                               @Value("${security.rate-limit.auth.window-seconds:60}") long windowSeconds) {
        this(maxRequests, windowSeconds, Clock.systemUTC());
    }

    AuthRateLimitFilter(int maxRequests, long windowSeconds, Clock clock) {
        this.maxRequests = maxRequests;
        this.windowMillis = windowSeconds * 1000;
        this.clock = clock;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (!HttpMethod.POST.equals(request.getMethod()) || !LIMITED_PATHS.contains(request.getURI().getPath())) {
            return chain.filter(exchange);
        }

        long now = clock.millis();
        if (windows.size() >= PURGE_THRESHOLD) {
            windows.values().removeIf(w -> w.start + windowMillis <= now);
        }

        String key = clientIp(request) + "|" + request.getURI().getPath();
        Window window = windows.compute(key, (k, w) ->
                (w == null || w.start + windowMillis <= now) ? new Window(now, 1) : new Window(w.start, w.count + 1));

        if (window.count <= maxRequests) {
            return chain.filter(exchange);
        }

        long retryAfterSeconds = Math.max(1, (window.start + windowMillis - now + 999) / 1000);
        exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        exchange.getResponse().getHeaders().set("Retry-After", String.valueOf(retryAfterSeconds));
        String body = String.format(
                "{\"status\":429,\"error\":\"Too Many Requests\",\"message\":\"Too many attempts. Try again in %d seconds.\"}",
                retryAfterSeconds);
        return exchange.getResponse().writeWith(
                Mono.just(exchange.getResponse().bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8))));
    }

    private static String clientIp(ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote == null) {
            return "unknown";
        }
        return remote.getAddress() != null ? remote.getAddress().getHostAddress() : remote.getHostString();
    }

    // Runs before JWT validation, so floods are rejected cheaply
    @Override
    public int getOrder() {
        return -2;
    }

    private record Window(long start, int count) {}
}
