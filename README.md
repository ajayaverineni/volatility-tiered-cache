# Volatility-Tiered Cache

Reference implementation and benchmark harness for volatility-tiered caching in
distributed commerce decisioning systems, accompanying the IEEE Software article
"How Stale Is Too Stale? Volatility-Tiered Caching in Distributed Commerce Systems"
by Ajay Averineni.

Data is classified by volatility and correctness cost; each tier gets its own
invalidation mechanism:

| Tier | Example data | Mechanism | Staleness bound |
|---|---|---|---|
| STATIC | device/accessory catalog | TTL with jitter | TTL |
| PROMOTIONAL | pricing, promotion rules | event-driven invalidation (Kafka) + version check | propagation delay |
| SESSION | line/session state | read-through, short TTL | seconds |

## Benchmark
Compares single-TTL vs tiered vs event-only under a synthetic promotion workload:
decision latency (p50/p99), stale-read rate per tier, invalidation propagation
delay, and behavior under consumer lag and node failure.

## License
Apache-2.0
