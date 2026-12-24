# Webhook delivery platform – project plan

Plan written Dec 22, 2026.

## Overview

We are building **Relay** (working name, rename freely), a multi-tenant webhook delivery platform in Java 21 and Spring Boot 4. Other apps send it events, and it delivers each one reliably to every subscriber, with retries, signing, rate limits and an AI diagnosis when an endpoint keeps failing. Target: about 8 weeks at 10–12 hours a week.

**Why this project:** any product that sends webhooks (payments, e-commerce, SaaS, fleet) needs reliable event delivery, and it is harder to get right than it looks.

**Done means:**

- A public GitHub repo that starts with one `docker compose up`
- Events survive a Kafka outage, a crashed worker and a subscriber that is down for hours, and none is delivered twice
- CI runs unit and integration tests on every push
- A Grafana dashboard and a k6 load-test report with real, measured numbers
- A README with the architecture diagram, design decisions and a demo GIF
- Every design decision is written down with its reasons

## Prerequisites

- JDK 21 (Eclipse Temurin), Git, and Docker with Compose
- 16 GB RAM recommended. With 8 GB, start only the containers each step needs.
- Postman or Bruno, for trying the API by hand
- k6, from Milestone 7
- A key for Google's Gemini API, from Milestone 8. It is optional: without one, there are only no diagnoses. Never commit it.

## Tech stack

Everything is free and runs locally in Docker, except the AI, which is Google's Gemini on its free tier. Nothing needs a paid account.

| Layer | Choice | What it covers |
| --- | --- | --- |
| Language and framework | Java 21, Spring Boot 4 (Web, Data JPA, Validation, Actuator) | Modern Java: records, virtual threads |
| Build | Maven, with Spotless for formatting | Standard build setup |
| Database | PostgreSQL 16, Flyway migrations, JSONB payloads | Schema design, query tuning |
| Messaging | Apache Kafka in KRaft mode, spring-kafka | Event-driven design |
| Cache and rate limits | Redis, Bucket4j | Per-tenant token buckets |
| Resilience | Resilience4j circuit breaker | Failure isolation |
| HTTP client | Spring WebClient with strict timeouts | Outbound calls done safely |
| Security | Spring Security, hashed API keys, JWT for admins, HMAC-SHA256 signing, AES-GCM secret encryption | RBAC, secrets handling |
| AI | Spring AI with Google's Gemini API | Practical AI in a backend |
| Testing | JUnit 5, Mockito, Testcontainers, WireMock, k6 with nginx as the subscriber | The full testing pyramid |
| Observability | Micrometer, Prometheus, Grafana, JSON logs with correlation IDs | Monitoring, debugging |
| DevOps | Docker, Docker Compose, GitHub Actions | CI/CD |

## Architecture and project structure

Relay is a modular monolith: one Spring Boot app with one package per module. The API and the workers can run as separate instances of the same image, so we only split into microservices if load forces it.

### Data flow

```
Producer app -> Ingestion API -> PostgreSQL (event + outbox, one transaction)
  -> Outbox relay -> Kafka (relay.events)
  -> Fan-out worker (finds matching endpoints) -> Kafka (relay.deliveries)
  -> Delivery worker (rate limit, circuit breaker, HMAC sign, HTTP send, record attempt)
  -> Subscriber endpoints
On failure: Retry scheduler (exponential backoff + jitter, SKIP LOCKED)
After 5 failures in a row: AI diagnosis, in the background
After the last attempt: Dead-letter queue (relay.dead-letter) -> replay API
```

The API saves each event and its outbox row in one transaction, so Kafka can be down without losing anything. The delivery worker is the core: it checks Redis rate limits and the circuit breaker, signs the payload and records every attempt.

### Project structure

```
relay/
  docker-compose.yml        Postgres, Kafka, Redis, Prometheus, Grafana
  CLAUDE.md                 rules and context for Claude Code
  docs/                     architecture diagram, decisions (ADRs), load-test reports
  load-tests/               k6 scripts
  .github/workflows/ci.yml
  src/main/java/dev/relay/
    tenant/       tenants, API keys, roles
    endpoint/     subscriber endpoints, secrets, rotation
    ingest/       POST /v1/events, idempotency, outbox
    fanout/       Kafka consumer, matches events to endpoints
    delivery/     signing, HTTP send, attempts, retries, DLQ
    ratelimit/    Redis token buckets
    diagnosis/    AI failure diagnosis
    common/       errors, security config, logging, metrics
  src/main/resources/db/migration/   Flyway SQL files
  src/test/java/...                  unit and Testcontainers tests
```

### Kafka topics

| Topic | Key | Purpose |
| --- | --- | --- |
| `relay.events` | tenant ID | New events from the outbox relay |
| `relay.deliveries` | endpoint ID | One message per event per endpoint |
| `relay.dead-letter` | endpoint ID | Deliveries that Relay has given up on |

## Data model and API

### Tables

| Table | Key columns | Notes |
| --- | --- | --- |
| `tenants` | id, name, status, created\_at | One per customer app |
| `api_keys` | id, tenant\_id, key\_hash, prefix, role, last\_used\_at | Store only a hash; show the key once on creation |
| `endpoints` | id, tenant\_id, url, secret\_enc, previous\_secret\_enc, event\_types\[\], status | Status: active, paused or failing |
| `events` | id, tenant\_id, type, payload (JSONB), idempotency\_key, created\_at | Unique on (tenant\_id, idempotency\_key) |
| `outbox` | id, event\_id, published\_at | Written in the same transaction as the event |
| `deliveries` | id, event\_id, endpoint\_id, status, attempt\_count, next\_retry\_at, last\_status\_code | Index on (status, next\_retry\_at) for the retry scheduler |
| `delivery_attempts` | id, delivery\_id, endpoint\_id, status\_code, latency\_ms, error, attempted\_at | One row per try |
| `diagnoses` | id, tenant\_id, endpoint\_id, status, evidence (JSONB), summary, likely\_cause, next\_steps\[\], created\_at | The AI’s explanation and the numbers it is based on |

Delivery status moves: `PENDING` → `IN_FLIGHT` → `SUCCEEDED`, or → `RETRY_SCHEDULED` → back to `IN_FLIGHT`, and after the last attempt → `DEAD`.

### Roles

| Role | Can do |
| --- | --- |
| `PLATFORM_ADMIN` | Manage tenants; no access to their events or deliveries |
| `TENANT_OWNER` | Manage own endpoints, keys and replays; send events |
| `TENANT_VIEWER` | Read own endpoints, deliveries and diagnoses only |

### API (version 1)

| Method and path | Purpose | Role |
| --- | --- | --- |
| `POST /v1/events` | Send an event; needs an `Idempotency-Key` header; returns 202 | Owner |
| `POST /v1/endpoints` | Register a subscriber; returns the signing secret once | Owner |
| `GET /v1/endpoints` | List endpoints | Viewer |
| `PATCH /v1/endpoints/{id}` | Change URL, event types or status | Owner |
| `POST /v1/endpoints/{id}/rotate-secret` | Issue a new signing secret | Owner |
| `GET /v1/deliveries?status=` | Delivery log, paged | Viewer |
| `GET /v1/deliveries/{id}/attempts` | Every try for one delivery | Viewer |
| `POST /v1/deliveries/{id}/replay` | Send a dead delivery again | Owner |
| `GET /v1/endpoints/{id}/diagnosis` | Latest AI diagnosis | Viewer |
| `POST /admin/token` | Exchange the admin key for a 30-minute token | Admin |
| `POST /admin/tenants` | Create a tenant and its first key | Admin |

Every delivery carries the headers `Relay-Event-Id`, `Relay-Timestamp` and `Relay-Signature` (HMAC-SHA256 of timestamp + body; two of them for 24 hours after a rotation). Errors use the RFC 7807 problem format.

## Milestones

Eight milestones, about one a week. Each one ends with green tests, a merged pull request and a tag (`v0.1` … `v0.8`). Don’t start the next one until the current one meets its done-when.

1. **Foundation (week 1)**
   - Spring Boot skeleton, `docker-compose.yml`, Flyway, `CLAUDE.md`
   - Tenants, API keys (hashed), endpoint CRUD, global error handling
   - Signing secrets encrypted with AES-GCM
   - Done when: `docker compose up` plus the app starts cleanly, and you can create a tenant and an endpoint with Postman using an API key
   - Learn: Flyway, why keys are hashed, Spring Security filter chain
2. **Event intake (week 2)**
   - `POST /v1/events` with idempotency keys
   - Transactional outbox and the relay that publishes to `relay.events`
   - Done when: sending the same key twice creates one event; stopping Kafka loses no events, and they publish once it restarts
   - Learn: the outbox pattern, at-least-once vs exactly-once
3. **Happy-path delivery (week 3)**
   - Fan-out consumer, delivery consumer, WebClient with timeouts
   - HMAC signing; WireMock as a fake subscriber
   - Done when: one event reaches three endpoints, signed, and every attempt is recorded
   - Learn: partition keys and ordering, consumer groups, HMAC
4. **Retries and dead letters (week 4)**
   - Exponential backoff with jitter, retry scheduler using `SELECT … FOR UPDATE SKIP LOCKED`
   - Dead-letter topic and the replay API
   - Done when: a subscriber down for 10 minutes gets every event after it recovers; two app instances never send the same retry
   - Learn: row locking, thundering herd, why jitter matters
5. **Protection and security (week 5)**
   - Per-tenant rate limits (Redis), circuit breaker per endpoint
   - RBAC roles, secret rotation, JWT for admins
   - Done when: one noisy tenant can’t slow the others; a viewer key gets 403 on writes; no secret is stored in plain text
   - Learn: token bucket, circuit breaker states, encryption vs hashing
6. **Tests and CI (week 6)**
   - Testcontainers integration tests for Postgres, Kafka and Redis
   - GitHub Actions: build, test, coverage report, Docker image
   - Smoke test that sends an event through the finished image
   - Done when: CI is green on every pull request, and every core package has at least 80% of its lines and branches covered
   - Learn: the testing pyramid, test isolation
7. **Observability and load (week 7)**
   - Custom metrics, Grafana dashboard, JSON logs with correlation IDs
   - k6 load tests; find one bottleneck, fix it, measure again
   - Done when: `docs/load-test.md` has before/after numbers you measured yourself
   - Learn: p95 vs average, connection pools, indexes, Kafka consumer lag
8. **AI diagnosis and polish (week 8)**
   - After 5 failures in a row, send only status codes, fixed kinds of failure and times (never payloads, URLs or secrets) to Gemini, and store the diagnosis
   - README, architecture diagram, demo script and GIF
   - Done when: a stranger can run the project from the README and understand it in 5 minutes
   - Learn: prompt design, keeping private data out of prompts

## How we work

### The loop for each milestone

1. Plan first: propose the steps, question them, then approve.
2. Tests first for the core logic, then the code.
3. Review every diff before accepting it.
4. Run the app and the tests, and try the feature by hand.
5. Commit in small steps with clear messages (`feat: add idempotency to event intake`), open a pull request, and merge once CI is green.
6. Write 3–5 lines in `docs/decisions/` on what was decided and why.
7. Break something on purpose (stop Kafka, kill a worker) and watch what happens.

### Ground rules

These live in `CLAUDE.md`:

- The stack, the package layout above and the current milestone
- Coding rules: constructor injection, records for DTOs, no business logic in controllers, every public service method tested
- Never commit secrets; config comes from environment variables
- Ask before adding a new dependency
- Run `./mvnw verify` before saying a task is done

## Load testing and metrics

Published numbers come only from Milestone 7 measurements, and each must be reproducible on demand.

### What to measure

| Metric | How |
| --- | --- |
| Intake throughput (events/s) and p95 latency of `POST /v1/events` | k6 ramp test |
| End-to-end delivery time, p50 and p95 | Time of sending inside each event, time of arrival in the subscriber’s log |
| Delivery success rate with 20% of subscribers failing | Endpoints that answer 503 or never answer |
| Recovery after a subscriber is down for 10 minutes | Count delivered vs sent |
| Duplicate deliveries under two worker instances | Should be 0; count by event ID |
| One bottleneck, before vs after the fix | Same k6 script, all runs saved in `docs/load-test/` |

Write down the laptop specs with every number, so the claim is honest and repeatable. The results are in [the load test report](load-test.md).
