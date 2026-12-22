# SquadUp

[![CI](https://github.com/RavindiFernando/SquadUp/actions/workflows/ci.yml/badge.svg)](https://github.com/RavindiFernando/SquadUp/actions/workflows/ci.yml)

A shared group wallet: friends top up their share before a plan, spend from one pool, and get any leftover back fairly. Each payment is charged only to the people it was for, so nobody fronts money and nobody settles up afterwards.

This is a portfolio project. Payments run through a mock gateway; no real money moves.

## Status

| Part | State |
| --- | --- |
| Squad service | Sign-up and sign-in (JWT), squads, invite links, join, leave, remove, close, auto-close, top-up deadline notices |
| Wallet and ledger service | Double-entry ledger, top-ups with a per-member cap, spends, ticket reservations, refunds through the gateway |
| Events between services | Outbox relay to Kafka, idempotent consumers, dead-letter topics |
| Mock payment gateway | Payments and refunds with HMAC-signed webhooks |
| Ticketing service (v2) | Not started |

## How it fits together

```
 Squad service :8081  ── squad.events ──────────▶  Wallet and ledger service :8082
 (users, squads,       ◀─ ledger.transactions ───   (ledger, top-ups, spends,
  membership, JWTs)                                   refunds, reservations)
                                                          │  HTTP + signed webhooks
                                                          ▼
                                                    Mock gateway (/mock-gateway)
```

- The two services talk only through Kafka. Every topic is keyed by squad ID, so one squad's events stay in order.
- Each service writes its events to an `outbox` table in the same database transaction as the change. A relay publishes them, so a crash cannot leave the database and Kafka out of step.
- Consumers record each event ID in `processed_events` in the same transaction as their change, so a redelivered event is ignored. An event that keeps failing goes to `<topic>.dlq`.
- The Squad service signs users in and issues HS256 JWTs. Both services verify them with the shared secret.
- `platform/` holds the shared plumbing: the outbox writer and relay, the event envelope, consumer dedupe, dead-letter handling and the JWT helpers.

## The ledger

- **No overdraft.** A spend locks the tagged members' balance rows in account-ID order, checks every share, then writes. If anyone is short, nothing is written and the response names each member and how much more they need.
- **The database enforces the rules too.**
  - Entries are append-only.
  - A deferred constraint trigger rejects any transaction that does not sum to zero.
  - `CHECK (balance_cents >= 0)` guards every member balance.
- **Idempotent.**
  - Spends are unique per caller and `Idempotency-Key`.
  - A top-up is credited once per gateway payment ID.
  - Refund retries reuse the same gateway key. After a time-out, the refund sender asks the gateway for the refund's status rather than sending a new refund.
- **Ticket money is reserved, not spent.** At queue join it moves to a `member_hold` account, so other spends cannot touch it. It is then either captured to the organiser or released. Expired reservations are released by a housekeeping job.
- **Fair refunds.** When a member leaves or the plan closes, their leftover goes back to their own top-ups, newest first, never more than each top-up's amount.
- **Hot rows avoided.** Only member and hold accounts have stored balances. System accounts are summed from entries.

## Run it

You need Java 21, Maven and Docker.

```bash
docker compose up -d                                   # PostgreSQL 16 and Kafka
mvn -q install -DskipTests
java -jar squad-service/target/squad-service-0.1.0-SNAPSHOT.jar     # :8081
java -jar wallet-service/target/wallet-service-0.1.0-SNAPSHOT.jar   # :8082
python3 scripts/e2e_demo.py                            # the whole flow, end to end
```

The demo:
1. Signs up two friends, creates a squad, and has the second friend join by invite link.
2. Tops both up through the mock gateway.
3. Shows the Rs 200,000 cap refusing an extra top-up.
4. Pays a villa deposit from the pool.
5. Closes the plan and waits until the gateway has confirmed both refunds.

The mock gateway fails any refund whose amount ends in 13 cents, so you can try the failure path too.

## Test it

```bash
mvn test    # needs Docker running: tests use Testcontainers PostgreSQL and Kafka
```

| Test | Proves |
| --- | --- |
| `EllaTripTest` | The design doc's worked example ends with refunds of exactly Rs 1,000 and Rs 7,000 |
| `ConcurrentSpendTest` | 400 simultaneous spends on one pool, and a close in the middle of the rush: no overdraft, every rupee accounted for |
| `RandomLedgerSequenceTest` | Random top-ups, spends, reservations, captures, releases and leaves: ledger rules and money conservation hold after every step |
| `LedgerGuardsTest` | The database refuses edits, unbalanced transactions and negative balances on its own |
| `TopupAndRefundFlowTest` | Top-up through the API and mock gateway, credited once; the cap; refunds settled or failed by webhook |
| `RefundSenderTest` | A refund that timed out is found at the gateway, not sent twice; a lost webhook is reconciled |
| `KafkaFlowTest`, `SquadKafkaFlowTest` | Outbox events reach Kafka keyed by squad; redeliveries are ignored; failing events land on the dead-letter topic |
| `SquadRulesTest` | 30 simultaneous joins never take a squad past 20; only the lead removes or closes; deadline notices go out once |
| `SplitCalculatorPropertiesTest` | jqwik: shares always sum to the total and differ by at most one cent |

GitHub Actions runs the whole suite on every push and pull request.

### Load tests

k6 scripts in [`load-tests/`](load-tests/) check the design doc's two load targets against a running Wallet service. Measured on one Apple M5 laptop running everything locally:

| Scenario | Result |
| --- | --- |
| 1,000 simultaneous spends on one squad's pool (200 clients) | 0 negative balances, ledger sums to zero, every retry replayed rather than charged twice; p95 536 ms under worst-case contention on one pool |
| 10,200 signed top-up webhooks in one minute, 10% delivered twice | every payment credited exactly once, 0 dropped, 0 errors; p95 5.4 ms, p99 16 ms |

Details and how to run them: [`load-tests/README.md`](load-tests/README.md).

## API

All endpoints except sign-up, sign-in and gateway webhooks need `Authorization: Bearer <token>`. Amounts are whole cents (`100` = Rs 1).

**Squad service (:8081)**

| Method and path | Does |
| --- | --- |
| `POST /api/auth/signup`, `POST /api/auth/login` | Returns a JWT |
| `POST /api/squads` | Create a squad (`TRIP`, `EVENT`, `HOUSE`, `GIFT`) with optional `topupDeadline` and `closesAt`; the lead gets an invite link |
| `GET /api/squads/{id}` | Members, roles and who has topped up (members only) |
| `POST /api/squads/join/{inviteToken}` | Join by invite link (at most 20 members) |
| `POST /api/squads/{id}/leave` | Leave; the Wallet refunds your leftover |
| `POST /api/squads/{id}/members/{memberId}/remove` | The lead removes a member |
| `POST /api/squads/{id}/close` | The lead closes the plan; the Wallet refunds everyone |

**Wallet service (:8082)**

| Method and path | Does |
| --- | --- |
| `GET /api/wallets/{squadId}` | Pool total and each member's available and reserved balance |
| `POST /api/wallets/{squadId}/topups` | Start a top-up; pay at the returned checkout (mock: `POST /mock-gateway/payments/{paymentId}/pay`) |
| `POST /api/wallets/{squadId}/spends` | Pay a merchant; `Idempotency-Key` header; split `EQUAL`, `CUSTOM` or `BY_ITEM` |
| `GET /api/wallets/{squadId}/refunds` | Refunds and their state |
| `POST /api/gateway/webhooks` | Gateway events, signed with HMAC-SHA256 in `X-Gateway-Signature` |
| `/api/wallets/admin/...` | Open, add member, leave, close; `ADMIN` role only (normally driven by Kafka) |

## Configuration

| Property | Default | Note |
| --- | --- | --- |
| `squadup.jwt.secret` (`SQUADUP_JWT_SECRET`) | dev value | Same in both services; at least 32 bytes |
| `squadup.gateway.webhook-secret` (`SQUADUP_GATEWAY_WEBHOOK_SECRET`) | dev value | Shared with the gateway |
| `squadup.wallet.topup-cap-cents` | 20000000 | Rs 200,000 per member per plan |
| `squadup.mock-gateway.enabled` | true | Turn off when pointing `squadup.gateway.base-url` at a real gateway |
| `squadup.squad.max-members` | 20 | |
