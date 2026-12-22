# SquadUp

[![CI](https://github.com/RavindiFernando/SquadUp/actions/workflows/ci.yml/badge.svg)](https://github.com/RavindiFernando/SquadUp/actions/workflows/ci.yml)

A shared group wallet: friends top up their share before a plan, spend from one pool, and get any leftover back fairly. Each payment is charged only to the people it was for, so nobody fronts money and nobody settles up afterwards.

This is a portfolio project. Payments run through a mock gateway; no real money moves.

![A squad in the SquadUp web app: the pool, each member's share with what they paid in and spent, and the activity feed](docs/web-app.png)

## Status

| Part | State |
| --- | --- |
| Web app | React app for the whole flow: sign up, create and join squads, top up through the mock checkout, split payments, close with refunds; updates live |
| Squad service | Sign-up and sign-in (JWT), squads, invite links, join, leave, remove, close, auto-close, top-up deadline notices |
| Wallet and ledger service | Double-entry ledger, top-ups with a per-member cap, spends, ticket reservations, refunds through the gateway |
| Events between services | Outbox relay to Kafka, idempotent consumers, dead-letter topics |
| Mock payment gateway | Payments and refunds with HMAC-signed webhooks |
| Containers | One multi-stage Dockerfile for both services, one for the web app; the whole stack runs from Docker Compose |
| CI/CD | GitHub Actions tests every push; passing pushes to `main` publish the three images to the GitHub Container Registry |
| Observability | OpenTelemetry traces that cross Kafka, business metrics, JSON logs, a Grafana dashboard |
| Ticketing service (v2) | Not started |

## Built with

| Layer | |
| --- | --- |
| Web app | React 19, TypeScript, Vite; hand-written CSS (forest green and lime, Plus Jakarta Sans bundled), responsive down to phones; served by nginx |
| Services | Java 21, Spring Boot 4.2, Spring Security (JWT), JDBC with Flyway migrations |
| Data and events | PostgreSQL 16 (a schema per service), Kafka with a transactional outbox |
| Testing | JUnit 5, Testcontainers, jqwik property tests, k6 load tests |
| Operations | Docker Compose, GitHub Actions CI/CD (images published to GHCR), OpenTelemetry with Grafana, Prometheus, Tempo and Loki |

## How it fits together

SquadUp is **client–server** at the top and **event-driven microservices** behind it:

- **Client:** the React single-page app. nginx serves it and routes each `/api` path to the service that owns it.
- **Services:** two Spring Boot services, each owning its own data in its own Postgres schema. They never call each other or read each other's tables. They exchange events through Kafka.
- **Inside each service:** layers. Controllers handle HTTP and JSON, services hold the business rules, and repositories run the SQL. The services return JSON only; the React app does all the rendering.

```mermaid
%%{init: {"flowchart": {"wrappingWidth": 320}}}%%
flowchart TB
    browser["<b>Web app</b><br/>React single-page app, in the browser"]
    nginx["<b>nginx</b> :8080<br/>serves the app, routes /api by path"]

    squad["<b>Squad service</b> :8081<br/>users, sign-in (JWT), squads,<br/>invites, membership"]
    wallet["<b>Wallet and ledger service</b> :8082<br/>double-entry ledger, top-ups,<br/>spends, refunds"]

    squaddb[("<b>Postgres</b><br/>squad schema<br/>+ outbox")]
    walletdb[("<b>Postgres</b><br/>wallet schema<br/>+ outbox")]

    subgraph kafka["Kafka · every topic keyed by squad ID"]
        squadtopic{{"squad.events"}}
        ledgertopic{{"ledger.transactions"}}
    end

    gateway["<b>Mock payment gateway</b><br/>stands in for a real provider"]

    browser -->|"REST + JWT"| nginx
    nginx -->|"/api/auth, /api/squads"| squad
    nginx -->|"/api/wallets"| wallet

    squad --> squaddb
    squad -. "publishes" .-> squadtopic
    squad -. "subscribes" .-> ledgertopic

    wallet -. "publishes" .-> ledgertopic
    wallet -. "subscribes" .-> squadtopic
    wallet --> walletdb
    wallet <-->|"payments, refunds,<br/>signed webhooks"| gateway

    classDef client fill:#ffffff,stroke:#1f4a3a,stroke-width:1.5px,color:#16261f
    classDef service fill:#1f4a3a,stroke:#1f4a3a,color:#ffffff
    classDef store fill:#e6f0d8,stroke:#3b6e57,color:#16261f
    classDef topic fill:#ddf2a0,stroke:#3b6e57,color:#16261f
    classDef external fill:#ffffff,stroke:#3b6e57,stroke-dasharray:5 4,color:#16261f
    class browser,nginx client
    class squad,wallet service
    class squaddb,walletdb store
    class squadtopic,ledgertopic topic
    class gateway external
    style kafka fill:#f4f7ec,stroke:#cbd8bb,color:#16261f
```

- The web app talks to both services through nginx on one origin, so the browser needs no CORS. It polls every 2 seconds, so a friend's payment, a gateway webhook or a Kafka event shows up without a refresh.
- The two services talk only through Kafka. Every topic is keyed by squad ID, so one squad's events stay in order.
- The mock payment gateway runs inside the Wallet service under `/mock-gateway`, standing in for an external provider. The Wallet calls it over HTTP, and it answers with HMAC-signed webhooks.
- Both services send traces, metrics and logs over OpenTelemetry to Grafana (see [Observe it](#observe-it)).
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

Everything in containers (only Docker needed). This starts PostgreSQL, Kafka, both services, the web app and Grafana:

```bash
docker compose --profile app up -d --build
open http://localhost:8080
```

To play a squad of friends, create an account, start a squad and copy its invite link. Open the link in a second tab and create a second account there: each tab keeps its own sign-in. Top up from both, pay from the pool, then close the plan and watch the refunds arrive.

To skip the build, use the images CI publishes from `main` to the GitHub Container Registry:

```bash
export SQUADUP_IMAGES=ghcr.io/ravindifernando/squadup SQUADUP_TAG=latest
docker compose --profile app pull
docker compose --profile app up -d --no-build
```

Grafana is on http://localhost:3000 (Dashboards > SquadUp > SquadUp overview). `python3 scripts/e2e_demo.py` runs the same flow through the APIs. Stop everything with `docker compose --profile app down`.

Or run the services yourself, with Java 21 and Maven. Here Compose starts only PostgreSQL 16 and Kafka; run each service in its own terminal (Squad on :8081, Wallet on :8082):

```bash
docker compose up -d
mvn -q install -DskipTests
java -jar squad-service/target/squad-service-0.1.0-SNAPSHOT.jar
java -jar wallet-service/target/wallet-service-0.1.0-SNAPSHOT.jar
```

To send their telemetry to Grafana as well, start `docker compose --profile observability up -d` and add `--spring.profiles.active=otel` to each `java -jar`.

Then run the web app with hot reload, on http://localhost:8080 (Node 24 or later). Vite forwards the API calls to the two services:

```bash
cd web
npm install
npm run dev
```

The demo:
1. Signs up two friends, creates a squad, and has the second friend join by invite link.
2. Tops both up through the mock gateway.
3. Shows the Rs 200,000 cap refusing an extra top-up.
4. Pays a villa deposit from the pool.
5. Closes the plan and waits until the gateway has confirmed both refunds.

The mock gateway fails any refund whose amount ends in 13 cents, so you can try the failure path too.

## Observe it

![SquadUp overview dashboard in Grafana](docs/grafana-dashboard.png)

Both services export traces, metrics and logs over OpenTelemetry (OTLP). In Compose they go to [grafana/otel-lgtm](https://github.com/grafana/docker-otel-lgtm): Grafana with Tempo, Prometheus and Loki. The dashboard in [`observability/grafana`](observability/grafana/) loads automatically.

**Traces follow a request across Kafka.** The outbox stores the W3C `traceparent` of the request that wrote each event. The relay publishes it as a Kafka header, and the consumer continues the same trace. In Tempo, `POST /api/squads` in the Squad service and the Wallet opening the squad's wallet appear as one trace, with the outbox delay visible between them.

**Metrics answer "is the money safe?" before "is the service up?":**

| Metric | What it shows |
| --- | --- |
| `squadup.ledger.violations` | Breaks found by the ledger invariant check (start-up, then on a schedule). Must be 0: the one to alert on |
| `squadup.money.moved` | Rupees topped up, spent and refunded, counted when their transaction commits |
| `squadup.events.written` | Every domain event either service commits, by type: the business activity |
| `squadup.ledger.refused`, `squadup.idempotent.replays` | Spends refused for insufficient funds; retries and duplicate webhooks answered without charging twice |
| `squadup.outbox.pending`, `squadup.outbox.oldest.age` | Events committed but not yet on Kafka, and how long the oldest has waited |
| `squadup.events.dead.lettered` | Events parked on a dead-letter topic after repeated failures |
| `squadup.refunds.open` | Refunds waiting on the gateway |
| `squadup.auth` | Sign-ups and sign-ins by outcome; failed sign-ins can mean password guessing |

Spring Boot adds HTTP latency histograms, JVM, connection pool and Kafka consumer lag metrics.

**Logs** are JSON (Elastic Common Schema) in containers, and every line written during a request carries its trace and span IDs. In Grafana, open a log line and jump to its trace.

The dashboard showed something worth knowing during the spend rush: with 200 clients on one squad, requests waited up to about 400 ms (p95) for one of the Wallet's 10 database connections. The row locks serialise the spends anyway, so a bigger pool would not make one squad faster. It would help with many busy squads at once.

## Test it

Docker must be running: the tests start PostgreSQL and Kafka with Testcontainers.

```bash
mvn test
```

| Test | Proves |
| --- | --- |
| `EllaTripTest` | The design doc's worked example ends with refunds of exactly Rs 1,000 and Rs 7,000 |
| `ConcurrentSpendTest` | 400 simultaneous spends on one pool, and a close in the middle of the rush: no overdraft, every rupee accounted for |
| `RandomLedgerSequenceTest` | Random top-ups, spends, reservations, captures, releases and leaves: ledger rules and money conservation hold after every step |
| `LedgerGuardsTest` | The database refuses edits, unbalanced transactions and negative balances on its own |
| `TopupAndRefundFlowTest` | Top-up through the API and mock gateway, credited once; the cap; refunds settled or failed by webhook |
| `RefundSenderTest` | A refund that timed out is found at the gateway, not sent twice; a lost webhook is reconciled |
| `KafkaFlowTest`, `SquadKafkaFlowTest` | Outbox events reach Kafka keyed by squad and carry their trace; redeliveries are ignored; failing events land on the dead-letter topic and are counted |
| `SquadRulesTest` | 30 simultaneous joins never take a squad past 20; only the lead removes or closes; deadline notices go out once |
| `SplitCalculatorPropertiesTest` | jqwik: shares always sum to the total and differ by at most one cent |

GitHub Actions runs the whole suite, type-checks and builds the web app, and builds all three Docker images on every push and pull request. When a push to `main` passes, it also publishes the images to the GitHub Container Registry as `ghcr.io/ravindifernando/squadup/{squad-service,wallet-service,web}`, tagged `latest` and with the commit SHA.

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
| `GET /api/squads` | Your squads, newest first, with your role in each |
| `GET /api/squads/{id}` | Members, roles and who has topped up (members only) |
| `GET /api/squads/invites/{inviteToken}` | What an invite link is for: the squad, its lead and how many have joined |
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
| `GET /api/wallets/{squadId}/activity` | Top-ups, spends (with each member's share) and refunds, newest first |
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
| `squadup.squad.invite-base-url` (`SQUADUP_INVITE_BASE_URL`) | `http://localhost:8080/join/` | Invite links open the web app's join page |
| `SPRING_PROFILES_ACTIVE` | none | `otel` exports telemetry over OTLP; `docker` switches logs to JSON. The Compose stack uses both |
| `OTLP_ENDPOINT` | `http://localhost:4318` | Where the `otel` profile sends traces, metrics and logs |
| `management.tracing.sampling.probability` | 1.0 | Every request traced; sample less in production |
