package dev.averineni.vtcache;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * In-memory reference implementation of volatility-tiered caching.
 * STATIC/PROMOTIONAL/SESSION entries expire by tier TTL; PROMOTIONAL
 * entries are additionally invalidated by versioned events.
 */
public final class TieredCache<V> {

    private final Map<String, VersionedEntry<V>> entries = new ConcurrentHashMap<>();
    private volatile long staleReads;
    private volatile long reads;

    public V get(String key, VolatilityTier tier, Supplier<VersionedEntry<V>> loader) {
        reads++;
        VersionedEntry<V> entry = entries.get(key);
        Instant now = Instant.now();
        if (entry != null && !entry.expired(now)) {
            return entry.value();
        }
        if (entry != null) {
            staleReads++;
        }
        VersionedEntry<V> loaded = loader.get();
        entries.put(key, loaded);
        return loaded.value();
    }

    /** Event-driven invalidation; out-of-order events are rejected. */
    public boolean invalidate(String key, long eventVersion) {
        VersionedEntry<V> entry = entries.get(key);
        if (entry == null) {
            return false;
        }
        if (!entry.acceptsInvalidation(eventVersion)) {
            return false;
        }
        return entries.remove(key, entry);
    }

    public long reads() { return reads; }
    public long staleReads() { return staleReads; }
    public int size() { return entries.size(); }
}
