# Relay

[![CI](https://github.com/dhruvSuhird/relay/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/dhruvSuhird/relay/actions/workflows/ci.yml)

Relay delivers webhooks. Your app sends it an event once, and Relay gets it to every subscriber: signed, repeated until it arrives, and without one customer slowing down another.

**Why it's needed:** calling a customer's URL is one line of code. But that server may be down for an hour, answer slowly, or be a fake. Your own app may crash halfway through. And one customer with a million events shouldn't delay everyone else's. Every product that sends webhooks has to solve this, and Relay solves it once.

![The demo: one event reaches three subscribers, a failed delivery is repeated, and a broken endpoint gets an explanation](docs/demo.gif)

## See it in a minute

You need Docker, JDK 21, `jq` and `openssl`.

```sh
git clone https://github.com/dhruvSuhird/relay.git
cd relay
scripts/demo.sh
```

The demo starts Relay in containers of its own, shows what is in the picture above, and removes everything at the end. The first run also downloads images and libraries, which takes a few minutes.

## How it works

```mermaid
flowchart TB
  app[Your app] -->|POST /v1/events| intake["<b>Intake</b><br>saves the event and a note to send it,<br>in one Postgres transaction"]
  intake -->|Kafka: relay.events| fanout["<b>Fan-out</b><br>finds every endpoint that wants the event"]
  fanout -->|Kafka: relay.deliveries| delivery["<b>Delivery</b><br>checks the limits in Redis, signs, sends<br>and saves each attempt"]
  delivery -->|signed POST| subscriber[Subscriber]
  delivery -->|failed| retry["<b>Retries</b><br>with growing pauses"]
  retry --> delivery
  delivery -->|10 attempts failed| dead["<b>Dead letters</b><br>kept for a replay"]
  delivery -.->|5 failures in a row| ai["<b>AI diagnosis</b><br>in the background"]
```

It is one Spring Boot app with a package per step, and `relay.events` and `relay.deliveries` are Kafka topics. You can run several instances side by side.

| When this happens | Relay does this |
| --- | --- |
| Kafka is down | Still accepts events, because they are saved in Postgres first, and sends them once Kafka is back |
| A subscriber is down | Tries up to 10 times over 7.5 to 15 hours, then keeps the event for a replay |
| An instance crashes while sending | Another one takes over after 30 seconds. The subscriber may get the event twice, but with the same ID. |
| The same event is sent twice | Creates it only once, thanks to the `Idempotency-Key` |
| One tenant sends far too much | Slows down that tenant, not the others |
| An endpoint keeps failing | Stops sending to it except for a test every 10 seconds, and asks an AI what is probably wrong |
| Redis or the AI is down | Delivers as before, without rate limits or without diagnoses |

It is built with Java 21, Spring Boot 4, PostgreSQL, Kafka, Redis, Resilience4j and Spring AI. Tests use Testcontainers, WireMock and k6. The reasons behind the design are in [docs/decisions](docs/decisions/), and the plan it followed is in [docs/PLAN.md](docs/PLAN.md).

## Run it

You need JDK 21 and Docker with Compose.

1. Create your local settings: `cp .env.example .env`, then fill in the first four empty values. Use `openssl rand -hex 16` for the database password and `openssl rand -base64 32` for each key.
2. Start Postgres, Kafka and Redis: `docker compose up -d --wait`. Relay also runs without Redis, but then without rate limits.
3. Start the app: `./mvnw spring-boot:run`
4. Check it: `curl localhost:8081/actuator/health`. Port 8081 only answers requests from the same machine.

To run Relay itself in a container too, replace step 3 with these two commands. The first one builds the jar, which the image then contains.

```sh
./mvnw package -DskipTests
docker compose --profile app up -d --build --wait
```

Postgres listens on port 5433 and Redis on 6380, so they don't clash with copies already installed on your machine.

## Try it

Get an admin token with the admin key from `.env`. It lasts 30 minutes.

```sh
curl -X POST localhost:8080/admin/token -H "Authorization: Bearer $RELAY_ADMIN_KEY"
```

Create a tenant with that token. The response contains the tenant's first API key, which is shown only once.

```sh
curl localhost:8080/admin/tenants \
  -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"name": "Acme"}'
```

Register an endpoint with that key. The response contains the signing secret, also shown only once.

```sh
curl localhost:8080/v1/endpoints \
  -H "Authorization: Bearer $API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"url": "https://example.com/hooks", "eventTypes": ["order.created"]}'
```

Send an event with the same key. If you repeat the request with the same `Idempotency-Key`, you get the original event back and nothing new is created.

```sh
curl localhost:8080/v1/events \
  -H "Authorization: Bearer $API_KEY" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: order-42" \
  -d '{"type": "order.created", "payload": {"orderId": 42}}'
```

See what happened to it:

```sh
curl localhost:8080/v1/deliveries -H "Authorization: Bearer $API_KEY"
curl localhost:8080/v1/deliveries/$DELIVERY_ID/attempts -H "Authorization: Bearer $API_KEY"
```

To deliver to a server on your own machine, set `RELAY_ALLOW_HTTP_ENDPOINTS=true` and `RELAY_ALLOW_PRIVATE_ADDRESSES=true` in `.env`. Never do this in production: it lets tenants reach your internal network.

To see the event in Kafka:

```sh
docker compose exec -e KAFKA_HEAP_OPTS=-Xmx96m kafka \
  /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic relay.events --from-beginning
```

For Postman, import `postman/relay.postman_collection.json`, set the `adminKey` variable, and run the requests in order. The collection saves the new keys and IDs for you.

## Receive a delivery

Each delivery is a `POST` with this body:

```json
{"id": "01a2...", "type": "order.created", "createdAt": "2026-12-23T10:00:00Z", "payload": {"orderId": 42}}
```

| Header | Meaning |
| --- | --- |
| `Relay-Event-Id` | The event's ID. A repeated delivery has the same one, so ignore IDs you have already handled. |
| `Relay-Timestamp` | When it was sent, in Unix seconds |
| `Relay-Signature` | `v1=` and the HMAC-SHA256 of `<timestamp>.<body>` in hex, made with your signing secret. After a rotation there are two, separated by a comma. |

Check the signature on the raw body, before parsing it, and refuse old timestamps:

```python
import hashlib, hmac, time

def is_from_relay(secret: str, headers, raw_body: bytes) -> bool:
    timestamp = headers["Relay-Timestamp"]
    if abs(time.time() - int(timestamp)) > 300:
        return False
    signed = timestamp.encode() + b"." + raw_body
    expected = "v1=" + hmac.new(secret.encode(), signed, hashlib.sha256).hexdigest()
    signatures = headers["Relay-Signature"].split(",")
    return any(hmac.compare_digest(expected, signature) for signature in signatures)
```

Answer with any 2xx status within 10 seconds. Anything else, including a redirect, counts as a failure.

Events can arrive more than once and out of order. A retried event may come after a newer one, so use `createdAt` if the order matters.

To change the secret, call `POST /v1/endpoints/{id}/rotate-secret`. For the next 24 hours, deliveries carry a signature for the new secret and one for the old, so you can switch at any time without losing one.

## When a delivery fails

Relay tries up to 10 times, with growing pauses:

| After attempt | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Longest pause | 10 s | 30 s | 90 s | 4.5 min | 13.5 min | 40.5 min | 2 h | 6 h | 6 h |

Each pause is shortened by a random amount of up to half, so Relay gives up after 7.5 to 15 hours. The delivery is then `DEAD`, and a message about it goes to the Kafka topic `relay.dead-letter`. A delivery also becomes `DEAD` if its endpoint is paused or deleted before the next attempt.

Once the subscriber works again, replay a dead delivery to give it 10 new attempts:

```sh
curl "localhost:8080/v1/deliveries?status=DEAD" -H "Authorization: Bearer $API_KEY"
curl -X POST localhost:8080/v1/deliveries/$DELIVERY_ID/replay -H "Authorization: Bearer $API_KEY"
```

The numbers are settings under `relay.delivery.retry` in `application.yml`.

If at least 80% of an endpoint's last 10 attempts failed (and at least 5), it shows as `FAILING`. Relay then stops sending to it, except for a test request about every 10 seconds, until one succeeds. Deliveries that come due in the meantime use up an attempt without being sent.

## Find out why an endpoint fails

After 5 failures in a row, Relay asks Google's Gemini what is probably wrong. Owners and viewers can read the answer:

```sh
curl localhost:8080/v1/endpoints/$ENDPOINT_ID/diagnosis -H "Authorization: Bearer $API_KEY"
```

It contains a summary, the likely cause, up to three next steps, the failures it is based on, and whether the endpoint has worked again since. An AI can be wrong, so treat it as a hint.

To turn this on, put a key from [Google AI Studio](https://aistudio.google.com/apikey) into `.env` as `RELAY_GEMINI_API_KEY`. Without a key, Relay does everything else as usual.

**What Google gets to see:** for up to 20 failures, the status code, the kind of failure (such as "no answer in time"), the response time and how long ago it was. It never gets payloads, URLs, names, IDs, keys or secrets. On the free tier, Google may use this data to improve its products. For real customers, use the paid tier; for users in the EU, the UK or Switzerland, Google requires it.

Relay asks at most once per hour for each endpoint, 10 times a day for each tenant and 100 times a day in total. These limits and the model are settings under `relay.diagnosis`.

## Limits

Each tenant can make 50 API requests per second, with bursts of up to 100. Beyond that, Relay answers 429, and `Retry-After` says how many seconds to wait. Sending the event again with the same `Idempotency-Key` is safe.

Relay sends each tenant up to 100 deliveries per second, and each running instance sends a tenant at most 10 at the same time. Deliveries above that wait and use up no attempt. The settings are under `relay.rate-limit` and `relay.delivery.concurrency`.

## Watch it

With Relay running, start Prometheus and Grafana:

```sh
docker compose --profile monitoring up -d --wait
```

The dashboard is at <http://localhost:3000>, without a login and only reachable from your machine. It shows the events coming in, the deliveries going out, what is waiting, and the app itself.

![The dashboard during a load test](docs/dashboard.png)

To find out what happened to one event, search the logs for its ID. They show when it was accepted, each attempt and its result. In the container, logs are JSON:

```sh
docker compose logs --no-log-prefix relay | grep $EVENT_ID
```

Every answer of the API also has a `Relay-Request-Id` header, which finds that request in the logs. Logs and metrics don't contain payloads, keys, secrets or endpoint URLs. Only if you turn on Spring's own debug logging do payloads and URLs appear in the logs, so don't use it in production.

## API

| Method and path | Purpose | Key |
| --- | --- | --- |
| `POST /admin/token` | Get an admin token for 30 minutes | Admin key |
| `POST /admin/tenants` | Create a tenant and its first key | Admin token |
| `GET /admin/tenants`, `GET /admin/tenants/{id}` | List or read tenants | Admin token |
| `PATCH /admin/tenants/{id}` | Rename, suspend or reactivate | Admin token |
| `POST /v1/api-keys` | Create another key; `role` is `TENANT_OWNER` (default) or `TENANT_VIEWER` | Owner |
| `GET /v1/api-keys` | List keys, without the keys themselves | Owner |
| `DELETE /v1/api-keys/{id}` | Revoke a key | Owner |
| `POST /v1/endpoints` | Register an endpoint | Owner |
| `GET /v1/endpoints`, `GET /v1/endpoints/{id}` | List or read endpoints | Viewer |
| `PATCH /v1/endpoints/{id}` | Change the URL, event types or status | Owner |
| `DELETE /v1/endpoints/{id}` | Delete an endpoint | Owner |
| `POST /v1/endpoints/{id}/rotate-secret` | Issue a new signing secret | Owner |
| `GET /v1/endpoints/{id}/diagnosis` | Read the latest AI diagnosis; 404 if there is none | Viewer |
| `POST /v1/events` | Send an event; needs an `Idempotency-Key` header | Owner |
| `GET /v1/deliveries` | List deliveries; filter with `?status=` | Viewer |
| `GET /v1/deliveries/{id}/attempts` | List every attempt for one delivery | Viewer |
| `POST /v1/deliveries/{id}/replay` | Send a `DEAD` delivery again | Owner |

Owner keys can also do everything that viewer keys can.

Lists take `page` (from 0) and `size` (up to 100). Errors use the RFC 7807 problem format.

## Test it

`./mvnw verify` runs all tests and checks the format and the coverage. Docker must be running, because the API tests start their own Postgres, Kafka and Redis. `./mvnw spotless:apply` fixes formatting.

Every package needs at least 80% of its lines and branches covered. The report is in `target/site/jacoco/index.html`.

`scripts/smoke-test.sh` starts the Docker image with everything it needs and sends events through it, including a retry and a diagnosis from a fake Google. It needs `jq`, `openssl` and a jar from `./mvnw package`, and it doesn't touch your own containers or data.

`scripts/check-diagnoses.sh` asks the real Gemini about eight typical problems and saves the answers for you to read. Run it after changing the model or the prompt. It needs your key and makes 24 requests.

CI does all of this for every pull request, and only a green one can be merged. The run's page shows the coverage of each module.

## Load tests

On a MacBook Air (M2, 8 GB) that also runs the load generator and the databases, Relay keeps up with about 875 events per second. In `v0.7`, at 300 per second, half of the events arrived within 0.33 seconds and 95% within 0.52. A subscriber that was down for 10 minutes got every event afterwards, and none twice. [The report](docs/load-test.md) explains how this was measured, which bottleneck was fixed and what the numbers don't show.

`load-tests/run.sh` repeats every number, in containers of its own; the report lists the exact commands. It needs `jq`, `openssl` and a jar from `./mvnw package`.

```sh
load-tests/run.sh intake     # the most events per second
load-tests/run.sh delivery   # the time from sending to arrival
load-tests/run.sh failing    # the same while 1 of 5 subscribers fails
load-tests/run.sh recovery   # two instances, subscriber down for 10 minutes
```
