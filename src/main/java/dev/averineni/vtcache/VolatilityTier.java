package dev.averineni.vtcache;

import java.time.Duration;

/** Data classes by volatility and correctness cost. */
public enum VolatilityTier {
    STATIC(Duration.ofHours(8)),
    PROMOTIONAL(Duration.ofMinutes(5)),
    SESSION(Duration.ofSeconds(30));

    private final Duration ttl;

    VolatilityTier(Duration ttl) {
        this.ttl = ttl;
    }

    public Duration ttl() {
        return ttl;
    }
}
