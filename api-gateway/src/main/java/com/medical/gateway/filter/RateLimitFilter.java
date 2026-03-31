package com.medical.gateway.filter;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.medical.common.util.ClientIpResolver;
import com.medical.common.util.LogSanitizer;
import com.medical.gateway.security.TrustedIdentity;
import com.medical.gateway.security.TrustedIdentityResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/**
 * In-memory token-bucket rate limiter per tenant.
 * suitable for a single gateway node
 */
@Component
public class RateLimitFilter extends AbstractGatewayFilterFactory<RateLimitFilter.Config> {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private final Cache<String, TokenBucket> buckets;
    private final double requestsPerSecond;
    private final int burstCapacity;

    public RateLimitFilter(
            @Value("${gateway.rate-limit.requests-per-second:20}") double requestsPerSecond,
            @Value("${gateway.rate-limit.burst-capacity:40}") int burstCapacity) {
        super(Config.class);
        this.requestsPerSecond = requestsPerSecond;
        this.burstCapacity = burstCapacity;
        this.buckets = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterAccess(Duration.ofMinutes(5))
                .build();
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            TrustedIdentity trustedIdentity = exchange.getAttribute(TrustedIdentityResolver.TRUSTED_IDENTITY_ATTRIBUTE);
            String tenantId = trustedIdentity != null ? trustedIdentity.tenantId() : null;
            String key = tenantId != null ? tenantId : ClientIpResolver.resolve(exchange);

            TokenBucket bucket = buckets.get(key,
                    k -> new TokenBucket(burstCapacity, requestsPerSecond));

            if (bucket.tryConsume()) {
                return chain.filter(exchange);
            }

            log.warn("Rate limit exceeded for key: {}", LogSanitizer.sanitizeForLog(key));
            exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
            exchange.getResponse().getHeaders().add("X-RateLimit-Retry-After", "1");
            return exchange.getResponse().setComplete();
        };
    }

    /**
     * Lock-free token-bucket implementation. Thread-safe via CAS loop.
     * Uses AtomicReference with an immutable State record to store both the
     * token count and the last-refill nanoTime without truncation.
     */
    private record State(int tokenMillis, long lastNanos) {}

    private static final class TokenBucket {
        private static final int MILLIS_PRECISION = 1000;

        private final int capacity;
        private final double refillRatePerNano;
        private final AtomicReference<State> state;

        TokenBucket(int capacity, double refillPerSecond) {
            this.capacity = capacity;
            this.refillRatePerNano = refillPerSecond / 1_000_000_000.0;
            this.state = new AtomicReference<>(new State(capacity * MILLIS_PRECISION, System.nanoTime()));
        }

        boolean tryConsume() {
            while (true) {
                State current = state.get();
                long now = System.nanoTime();
                long elapsed = now - current.lastNanos();
                long rawRefill = current.tokenMillis() + (long) (elapsed * refillRatePerNano * MILLIS_PRECISION);
                int refilled = (int) Math.min((long) capacity * MILLIS_PRECISION, rawRefill);

                if (refilled < MILLIS_PRECISION) {
                    return false;
                }

                State next = new State(refilled - MILLIS_PRECISION, now);
                if (state.compareAndSet(current, next)) {
                    return true;
                }
            }
        }
    }

    public static class Config {
    }
}
