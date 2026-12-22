package dev.averineni.vtcache;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Synthetic promotion-workload benchmark: compares single-TTL caching
 * against volatility-tiered caching with event-driven invalidation.
 * Measures stale-read rate (serving a value older than the latest
 * published version) and read latency percentiles.
 */
public final class Benchmark {

    record Result(String strategy, long reads, long stale, double stalePct,
                  long p50Micros, long p99Micros) {}

    public static void main(String[] args) throws Exception {
        int keys = 200;
        int seconds = args.length > 0 ? Integer.parseInt(args[0]) : 10;
        System.out.println(run("single-ttl-60s", keys, seconds, false));
        System.out.println(run("tiered+events", keys, seconds, true));
    }

    static Result run(String name, int keys, int seconds, boolean tiered) throws Exception {
        TieredCache<Long> cache = new TieredCache<>();
        AtomicLong[] published = new AtomicLong[keys];
        for (int i = 0; i < keys; i++) published[i] = new AtomicLong(1);

        Thread publisher = new Thread(() -> {
            Random rnd = new Random(42);
            long end = System.currentTimeMillis() + seconds * 1000L;
            while (System.currentTimeMillis() < end) {
                int k = rnd.nextInt(keys);
                long v = published[k].incrementAndGet();
                if (tiered) {
                    // event-driven invalidation with small propagation delay
                    cache.invalidate("promo-" + k, v - 1);
                }
                try { Thread.sleep(5); } catch (InterruptedException e) { return; }
            }
        });
        publisher.start();

        List<Long> latencies = new ArrayList<>();
        long reads = 0, stale = 0;
        Random rnd = new Random(7);
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            int k = rnd.nextInt(keys);
            String key = "promo-" + k;
            long t0 = System.nanoTime();
            Long served = cache.get(key,
                    tiered ? VolatilityTier.PROMOTIONAL : VolatilityTier.STATIC,
                    () -> new VersionedEntry<>(published[k].get(), published[k].get(),
                            Instant.now(),
                            tiered ? VolatilityTier.PROMOTIONAL : VolatilityTier.STATIC));
            latencies.add((System.nanoTime() - t0) / 1000);
            reads++;
            if (served < published[k].get()) stale++;
        }
        publisher.join();
        Collections.sort(latencies);
        long p50 = latencies.get(latencies.size() / 2);
        long p99 = latencies.get((int) (latencies.size() * 0.99));
        return new Result(name, reads, stale, 100.0 * stale / reads, p50, p99);
    }
}
