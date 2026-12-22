# Load tests

Two [k6](https://k6.io) scripts that check the design doc's load targets against a running Wallet service. Each one ends by asking the service to reconcile its books, and fails if a single cent is out of place.

| Script | Design doc target | What it does |
| --- | --- | --- |
| `spend-rush.js` | 1,000 simultaneous spends on one squad's pool: no balance below zero, and the ledger sums to zero | One squad of 20 members, each topped up to the Rs 200,000 cap (Rs 4,000,000 pool). 200 virtual users fire 1,000 spends at once, each split equally across 1–5 random members for Rs 500–10,000. Demand is larger than the pool, so members run dry mid-rush and later spends must be refused. One in ten accepted spends is retried with the same `Idempotency-Key` and must return the original transaction. |
| `topup-burst.js` | 10,000 top-ups per minute, each confirmed top-up credited exactly once | 50 squads × 20 members. Signed gateway webhooks arrive at a constant 170 per second for 60 seconds. One in ten is delivered twice, as real gateways sometimes do. The number and total of credited top-ups must equal the number of distinct payments sent. |

`lib.js` mints HS256 tokens and signs webhooks with the same local-dev secrets as `application.yml`. Pass `-e SQUADUP_JWT_SECRET=… -e SQUADUP_GATEWAY_WEBHOOK_SECRET=…` to test a service configured differently.

## Run

```bash
docker compose up -d
java -jar wallet-service/target/wallet-service-0.1.0-SNAPSHOT.jar
load-tests/run.sh            # writes the k6 summaries to load-tests/results/
```

`run.sh` exits non-zero if any check or threshold fails.

## Results

Measured on 22 December 2026 on one Apple M5 laptop (10 cores, 24 GB). Everything ran on that machine at once: k6, the Wallet service (default JVM settings, 10-connection Hikari pool), and PostgreSQL 16 plus Kafka in Docker. Treat the numbers as a floor for this design, not a production benchmark. The raw k6 output is in [`results/`](results/).

### Spend rush: 1,000 spends on one pool

| Measure | Result |
| --- | --- |
| Spends | 1,000 from 200 concurrent clients, finished in about 1.5 s (660 per second) |
| Outcome | 213 accepted, 787 refused with 422 and the shortfall per member |
| Retries with the same key | 26, all returned the original transaction with no second charge |
| Latency | median 183 ms, p95 536 ms, p99 654 ms |
| Unexpected errors | 0 |
| Negative balances | 0 |
| Reconciliation | Rs 4,000,000 topped up = Rs 2,944,379 still in the pool + Rs 1,055,621 spent |
| Ledger check | every transaction balanced; the ledger sums to zero; stored balances match the entries |

All 1,000 requests hit the same 20 balance rows, which every spend must lock, so they queue behind each other. The latency is that queue, the worst case by design. Spends on different squads do not contend.

### Top-up burst: 10,200 top-ups in one minute

| Measure | Result |
| --- | --- |
| Distinct payments | 10,200 over 60 s (170 per second), plus 1,020 duplicate deliveries |
| Dropped iterations | 0: the service kept up with the arrival rate |
| Latency per webhook | median 4.1 ms, p95 5.4 ms, p99 16.2 ms |
| Unexpected errors | 0 |
| Credited | exactly 10,200 top-ups, Rs 10,200,000: every payment once, every duplicate ignored |
| Reconciliation | all 50 squads balance; ledger check healthy |
