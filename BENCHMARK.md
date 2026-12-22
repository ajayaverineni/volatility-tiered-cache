# Benchmark: volatility-tiered caching vs single TTL

Discrete-event simulation with a simulated clock (`Benchmark.java`), run
2026-12-22 with Temurin JDK 25. Deterministic per seed; three seeds shown.

## Workload

- 10,000 keys: 7,000 static catalog, 2,500 promotional, 500 session.
- Read-heavy: ~2.02M reads over 2 simulated hours (~280 reads/s),
  Zipf-skewed popularity; promotional keys take ~55% of reads,
  catalog ~35%, session ~10%.
- Promotion changes in bursts: a launch event every 20 minutes updates
  300 promotional keys within 2 s, plus a trickle of ~1 individual
  update per 30 s between launches. Quiet periods have no changes.
- Catalog keys change rarely (mean interval 7 days per key);
  session keys change about once a minute.
- Event-driven invalidation propagation delay: lognormal, median
  250 ms; the third launch burst suffers a 30 s consumer-lag spike.

## Strategies

1. **single-ttl-60s** — every key cached 60 s.
2. **single-ttl-5min** — every key cached 5 min.
3. **tiered+events** — static: 8 h TTL with ±10% jitter; promotional:
   5 min TTL plus versioned event invalidation; session: 10 s TTL.

A read is stale if the served version is older than the latest
published version. Origin loads = misses falling through to the
system of record.

## Results

### Seed 42 (2,015,809 reads, 61,856 updates)

| Strategy | Stale reads | Promo stale (% of promo reads) | Origin loads | Hit rate |
|---|---|---|---|---|
| single-ttl-60s | 40,485 (2.008%) | 2,318 (0.225%) | 473,274 | 76.52% |
| single-ttl-5min | 94,516 (4.689%) | 7,469 (0.725%) | 172,920 | 91.42% |
| tiered+events | 6,812 (0.338%) | 401 (0.039%) | 126,416 | 93.73% |

### Seed 7 (2,018,587 reads, 61,784 updates)

| Strategy | Stale reads | Promo stale (% of promo reads) | Origin loads | Hit rate |
|---|---|---|---|---|
| single-ttl-60s | 39,966 (1.980%) | 2,204 (0.213%) | 473,368 | 76.55% |
| single-ttl-5min | 94,216 (4.667%) | 7,632 (0.739%) | 173,024 | 91.43% |
| tiered+events | 7,961 (0.394%) | 429 (0.042%) | 126,027 | 93.76% |

### Seed 123 (2,016,964 reads, 61,888 updates)

| Strategy | Stale reads | Promo stale (% of promo reads) | Origin loads | Hit rate |
|---|---|---|---|---|
| single-ttl-60s | 39,179 (1.942%) | 2,155 (0.209%) | 473,289 | 76.53% |
| single-ttl-5min | 94,313 (4.676%) | 7,669 (0.743%) | 172,835 | 91.43% |
| tiered+events | 10,514 (0.521%) | 359 (0.035%) | 126,095 | 93.75% |

## Reading the numbers

- Tiered+events cuts promotional stale reads ~5–6× versus a 60 s
  single TTL and ~18–21× versus 5 min, while also producing the
  fewest origin loads (126k vs 473k / 173k) — it does not buy
  freshness with origin traffic.
- Under single-TTL strategies, most stale reads are session keys
  (~37k of ~40k at 60 s): one TTL cannot be short enough for session
  state and long enough for catalog data at the same time.
- Remaining tiered staleness is mostly static catalog entries served
  past a rare catalog change (mean stale age is large because the
  8 h TTL bounds it, not because it is common). That is the deliberate
  trade: catalog staleness has low correctness cost, promotional
  staleness quotes the wrong price.
- The 30 s consumer-lag spike during the third burst is included in
  these numbers; promotional staleness stays under 0.05% of
  promotional reads despite it.

## Reproduce

```sh
javac -d out src/main/java/dev/averineni/vtcache/*.java
java -cp out dev.averineni.vtcache.Benchmark 42
```
