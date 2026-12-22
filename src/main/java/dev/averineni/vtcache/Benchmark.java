package dev.averineni.vtcache;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Discrete-event benchmark with a simulated clock, comparing cache
 * invalidation strategies under a realistic commerce workload:
 *
 * <ul>
 *   <li>10,000 keys: 7,000 static catalog, 2,500 promotional, 500 session.</li>
 *   <li>Read-heavy traffic: ~2M reads over 2 simulated hours, Zipf-skewed
 *       popularity (a few hot promotions take most reads).</li>
 *   <li>Promotion changes arrive in bursts: a "launch event" every
 *       20 minutes updates 300 promotional keys at once, with a slow
 *       trickle of individual updates between launches and quiet periods
 *       where nothing changes. Catalog keys change rarely (mean 7 days);
 *       session keys change about once a minute.</li>
 *   <li>Event-driven invalidation has a propagation delay: lognormal,
 *       median 250 ms, with one consumer-lag spike (30 s) during the
 *       third launch burst.</li>
 * </ul>
 *
 * Strategies: single TTL of 60 s, single TTL of 5 min, and
 * volatility-tiered (static 8 h TTL with jitter, promotional 5 min TTL
 * plus versioned event invalidation, session 10 s TTL).
 *
 * A read is "stale" if the served version is older than the latest
 * published version at read time. "Origin loads" counts cache misses
 * that fall through to the system of record.
 */
public final class Benchmark {

    private static final int STATIC_KEYS = 7_000;
    private static final int PROMO_KEYS = 2_500;
    private static final int SESSION_KEYS = 500;
    private static final int KEYS = STATIC_KEYS + PROMO_KEYS + SESSION_KEYS;
    private static final double SIM_SECONDS = 7_200;
    private static final double READS_PER_SECOND = 280;
    private static final double BURST_INTERVAL = 1_200;
    private static final int BURST_SIZE = 300;

    enum Kind { STATIC, PROMO, SESSION }

    record Update(double at, int key, double invalidationDelay) {}
    record Read(double at, int key) {}

    record Result(String strategy, long reads, long stale, double stalePct,
                  double meanStaleAgeSec, double p99StaleAgeSec,
                  long originLoads, double hitPct,
                  long staleStatic, long stalePromo, long staleSession,
                  long readsPromo) {
        @Override public String toString() {
            return String.format(
                "%-16s reads=%d stale=%d (%.3f%%) [static=%d promo=%d (%.4f%% of promo reads) session=%d] meanStaleAge=%.1fs p99StaleAge=%.1fs originLoads=%d hitRate=%.2f%%",
                strategy, reads, stale, stalePct, staleStatic, stalePromo,
                100.0 * stalePromo / readsPromo, staleSession,
                meanStaleAgeSec, p99StaleAgeSec, originLoads, hitPct);
        }
    }

    public static void main(String[] args) {
        long seed = args.length > 0 ? Long.parseLong(args[0]) : 42L;
        Workload w = generate(seed);
        System.out.println("seed=" + seed + " reads=" + w.reads.size()
                + " updates=" + w.updates.size());
        System.out.println(run("single-ttl-60s", w, 60, false));
        System.out.println(run("single-ttl-5min", w, 300, false));
        System.out.println(run("tiered+events", w, 0, true));
    }

    private record Workload(List<Read> reads, List<Update> updates) {}

    private static Kind kindOf(int key) {
        if (key < STATIC_KEYS) return Kind.STATIC;
        if (key < STATIC_KEYS + PROMO_KEYS) return Kind.PROMO;
        return Kind.SESSION;
    }

    private static Workload generate(long seed) {
        Random rnd = new Random(seed);
        double[] weight = new double[KEYS];
        for (int i = 0; i < KEYS; i++) {
            int rankInClass = switch (kindOf(i)) {
                case STATIC -> i;
                case PROMO -> i - STATIC_KEYS;
                case SESSION -> i - STATIC_KEYS - PROMO_KEYS;
            };
            double classShare = switch (kindOf(i)) {
                case STATIC -> 0.35;
                case PROMO -> 0.55;
                case SESSION -> 0.10;
            };
            int classSize = switch (kindOf(i)) {
                case STATIC -> STATIC_KEYS;
                case PROMO -> PROMO_KEYS;
                case SESSION -> SESSION_KEYS;
            };
            weight[i] = classShare / (rankInClass + 10);
            weight[i] *= Math.log(classSize + 10);
        }
        double[] cumulative = new double[KEYS];
        double sum = 0;
        for (int i = 0; i < KEYS; i++) { sum += weight[i]; cumulative[i] = sum; }

        List<Read> reads = new ArrayList<>();
        double t = 0;
        while (t < SIM_SECONDS) {
            t += -Math.log(1 - rnd.nextDouble()) / READS_PER_SECOND;
            double pick = rnd.nextDouble() * sum;
            int key = Arrays.binarySearch(cumulative, pick);
            if (key < 0) key = -key - 1;
            if (key >= KEYS) key = KEYS - 1;
            reads.add(new Read(t, key));
        }

        List<Update> updates = new ArrayList<>();
        for (int i = 0; i < STATIC_KEYS; i++) {
            double at = -Math.log(1 - rnd.nextDouble()) * 7 * 24 * 3600;
            while (at < SIM_SECONDS) {
                updates.add(new Update(at, i, delay(rnd)));
                at += -Math.log(1 - rnd.nextDouble()) * 7 * 24 * 3600;
            }
        }
        for (int i = STATIC_KEYS + PROMO_KEYS; i < KEYS; i++) {
            double at = rnd.nextDouble() * 60;
            while (at < SIM_SECONDS) {
                updates.add(new Update(at, i, delay(rnd)));
                at += 45 + rnd.nextDouble() * 30;
            }
        }
        double at = 30;
        while (at < SIM_SECONDS) {
            int key = STATIC_KEYS + rnd.nextInt(PROMO_KEYS);
            updates.add(new Update(at, key, delay(rnd)));
            at += -Math.log(1 - rnd.nextDouble()) * 30;
        }
        int burst = 0;
        for (double b = BURST_INTERVAL; b < SIM_SECONDS; b += BURST_INTERVAL) {
            burst++;
            for (int i = 0; i < BURST_SIZE; i++) {
                int key = STATIC_KEYS + rnd.nextInt(PROMO_KEYS);
                double d = (burst == 3) ? 30.0 : delay(rnd);
                updates.add(new Update(b + rnd.nextDouble() * 2, key, d));
            }
        }
        updates.sort((a, b2) -> Double.compare(a.at, b2.at));
        return new Workload(reads, updates);
    }

    private static double delay(Random rnd) {
        return Math.exp(rnd.nextGaussian() * 0.8 + Math.log(0.25));
    }

    private static Result run(String name, Workload w, double singleTtl, boolean tiered) {
        long[] publishedVersion = new long[KEYS];
        double[] publishedAt = new double[KEYS];
        Arrays.fill(publishedVersion, 1);
        long[] cachedVersion = new long[KEYS];
        double[] cachedAt = new double[KEYS];
        double[] cachedTtl = new double[KEYS];
        Arrays.fill(cachedVersion, -1);
        Random jitter = new Random(99);

        record Invalidation(double at, int key, long version) {}
        List<Invalidation> pending = new ArrayList<>();

        long reads = 0, stale = 0, originLoads = 0;
        long[] staleByKind = new long[3];
        long readsPromo = 0;
        List<Double> staleAges = new ArrayList<>();
        int ui = 0;
        List<Update> updates = w.updates;

        for (Read read : w.reads) {
            while (ui < updates.size() && updates.get(ui).at <= read.at) {
                Update u = updates.get(ui++);
                publishedVersion[u.key]++;
                publishedAt[u.key] = u.at;
                if (tiered && kindOf(u.key) == Kind.PROMO) {
                    pending.add(new Invalidation(u.at + u.invalidationDelay,
                            u.key, publishedVersion[u.key] - 1));
                }
            }
            if (tiered && !pending.isEmpty()) {
                pending.removeIf(inv -> {
                    if (inv.at > read.at) return false;
                    if (cachedVersion[inv.key] != -1
                            && inv.version >= cachedVersion[inv.key]) {
                        cachedVersion[inv.key] = -1;
                    }
                    return true;
                });
            }
            int key = read.key;
            reads++;
            if (kindOf(key) == Kind.PROMO) readsPromo++;
            boolean hit = cachedVersion[key] != -1
                    && read.at - cachedAt[key] < cachedTtl[key];
            if (!hit) {
                originLoads++;
                cachedVersion[key] = publishedVersion[key];
                cachedAt[key] = read.at;
                cachedTtl[key] = tiered ? switch (kindOf(key)) {
                    case STATIC -> 7 * 24 * 3600 * (0.9 + 0.2 * jitter.nextDouble());
                    case PROMO -> 300;
                    case SESSION -> 10;
                } : singleTtl;
            }
            if (cachedVersion[key] < publishedVersion[key]) {
                stale++;
                staleByKind[kindOf(key).ordinal()]++;
                staleAges.add(read.at - publishedAt[key]);
            }
        }
        staleAges.sort(Double::compare);
        double meanAge = staleAges.stream().mapToDouble(Double::doubleValue)
                .average().orElse(0);
        double p99Age = staleAges.isEmpty() ? 0
                : staleAges.get((int) (staleAges.size() * 0.99));
        return new Result(name, reads, stale, 100.0 * stale / reads,
                meanAge, p99Age, originLoads,
                100.0 * (reads - originLoads) / reads,
                staleByKind[0], staleByKind[1], staleByKind[2], readsPromo);
    }
}
