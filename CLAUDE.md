# Relay

Multi-tenant webhook delivery platform. Other apps send events; Relay delivers each one to every subscriber with retries, signing and rate limits. The full plan is in `docs/PLAN.md`: read the section for the current milestone before starting work.

**Current milestone: 8 (AI diagnosis and polish).** Update this line when a milestone starts. Don't build things that belong to a later milestone.

## Stack

- Java 21, Spring Boot 4.2 (exact version in `pom.xml`), Maven, Spotless
- PostgreSQL 16 with Flyway, Apache Kafka (KRaft), Redis with Bucket4j, Resilience4j
- Spring AI with Google's Gemini API, only for diagnoses
- JUnit 5, Mockito, Testcontainers, WireMock, k6
- Prometheus and Grafana (`monitoring/`)

## Package layout

Modular monolith: one Spring Boot app, one package per module under `src/main/java/dev/relay/`.

| Package | Owns |
| --- | --- |
| `tenant` | Tenants, API keys, roles |
| `endpoint` | Subscriber endpoints, secrets, rotation |
| `ingest` | `POST /v1/events`, idempotency, outbox |
| `fanout` | Kafka consumer that matches events to endpoints |
| `delivery` | Signing, HTTP send, attempts, retries, DLQ |
| `ratelimit` | Redis token buckets |
| `diagnosis` | AI failure diagnosis |
| `common` | Errors, security config, logging, metrics |

Flyway migrations are in `src/main/resources/db/migration/`. Never edit a migration that has been merged; add a new one.

## Coding rules

- Constructor injection only.
- Records for DTOs.
- No business logic in controllers.
- Every public service method is tested.
- Core logic is written test first.

## Safety rules

- Never commit secrets. Config comes from environment variables.
- Ask before adding a new dependency.
- Run `./mvnw verify` before saying a task is done. It fails if a package has less than 80% of its lines or branches covered.
- After changing the image, `docker-compose.yml` or default settings, also run `scripts/smoke-test.sh`.
- Never put a tenant, endpoint or event ID into a metric, or a payload, secret, key or URL into a log line.
- Only numbers and Relay's own fixed kinds of failure may go to the AI. Never send it text from a tenant, a subscriber or an error message.
- After changing the AI model or the prompt, run `scripts/check-diagnoses.sh` and read the answers.
- Numbers in `docs/load-test.md` only come from `load-tests/run.sh`, with the raw results saved next to them.

## Workflow

- One feature branch per milestone (`milestone-N-name`), with small commits such as `feat: add idempotency to event intake`.
- When the milestone's done-when is met, open a pull request with `gh`. Claude merges it and tags `v0.N` once CI is green, every check in the plan passes and the owner has approved.
- `main` only accepts pull requests with green CI, so small fixes need one too.
- Propose a plan and wait for approval before writing code for a milestone.
- Claude writes the code and the notes in `docs/decisions/`; the owner reviews every diff. Explain each design decision briefly: what was chosen, why, and the trade-off.
- The development machine has 8 GB of RAM. Start only the containers a task needs, and keep memory limits in `docker-compose.yml`.
