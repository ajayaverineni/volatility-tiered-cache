package dev.averineni.vtcache;

import java.time.Instant;

/**
 * A cached value with a monotonic version. Invalidation events carry the
 * version they invalidate; an event older than the entry's version is
 * rejected so out-of-order events cannot resurrect stale data.
 */
public record VersionedEntry<V>(V value, long version, Instant storedAt, VolatilityTier tier) {

    public boolean acceptsInvalidation(long eventVersion) {
        return eventVersion >= version;
    }

    public boolean expired(Instant now) {
        return storedAt.plus(tier.ttl()).isBefore(now);
    }
}
