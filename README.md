# Relay

A multi-tenant webhook delivery platform in Java 21 and Spring Boot. Apps send Relay an event, and Relay delivers it to every subscriber.

**Status:** Milestone 4 of 8. Relay accepts events, delivers them, signed, to every subscribed endpoint, and retries failed deliveries. What comes next is in [the plan](docs/PLAN.md).

## Run it

You need JDK 21 and Docker with Compose.

1. Create your local settings: `cp .env.example .env`, then fill in the three empty values. Use `openssl rand -hex 16` for the database password and `openssl rand -base64 32` for each key.
2. Start Postgres and Kafka: `docker compose up -d --wait postgres kafka`. Plain `docker compose up -d` also starts Redis, which nothing uses yet.
3. Start the app: `./mvnw spring-boot:run`
4. Check it: `curl localhost:8080/actuator/health`

Postgres listens on port 5433 and Redis on 6380, so they don't clash with copies already installed on your machine.

## Try it

Create a tenant with the admin key from `.env`. The response contains the tenant's first API key, which is shown only once.

```sh
curl localhost:8080/admin/tenants \
  -H "Authorization: Bearer $RELAY_ADMIN_KEY" \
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
| `Relay-Signature` | `v1=` and the HMAC-SHA256 of `<timestamp>.<body>` in hex, made with your signing secret |

Check the signature on the raw body, before parsing it, and refuse old timestamps:

```python
import hashlib, hmac, time

def is_from_relay(secret: str, headers, raw_body: bytes) -> bool:
    timestamp = headers["Relay-Timestamp"]
    if abs(time.time() - int(timestamp)) > 300:
        return False
    signed = timestamp.encode() + b"." + raw_body
    expected = "v1=" + hmac.new(secret.encode(), signed, hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, headers["Relay-Signature"])
```

Answer with any 2xx status within 10 seconds. Anything else, including a redirect, counts as a failure.

Events can arrive more than once and out of order. A retried event may come after a newer one, so use `createdAt` if the order matters.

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

## API

| Method and path | Purpose | Key |
| --- | --- | --- |
| `POST /admin/tenants` | Create a tenant and its first key | Admin |
| `GET /admin/tenants`, `GET /admin/tenants/{id}` | List or read tenants | Admin |
| `PATCH /admin/tenants/{id}` | Rename, suspend or reactivate | Admin |
| `POST /v1/api-keys` | Create another key | Tenant |
| `GET /v1/api-keys` | List keys, without the keys themselves | Tenant |
| `DELETE /v1/api-keys/{id}` | Revoke a key | Tenant |
| `POST /v1/endpoints` | Register an endpoint | Tenant |
| `GET /v1/endpoints`, `GET /v1/endpoints/{id}` | List or read endpoints | Tenant |
| `PATCH /v1/endpoints/{id}` | Change the URL, event types or status | Tenant |
| `DELETE /v1/endpoints/{id}` | Delete an endpoint | Tenant |
| `POST /v1/events` | Send an event; needs an `Idempotency-Key` header | Tenant |
| `GET /v1/deliveries` | List deliveries; filter with `?status=` | Tenant |
| `GET /v1/deliveries/{id}/attempts` | List every attempt for one delivery | Tenant |
| `POST /v1/deliveries/{id}/replay` | Send a `DEAD` delivery again | Tenant |

Lists take `page` (from 0) and `size` (up to 100). Errors use the RFC 7807 problem format.

## Test it

`./mvnw verify` runs all tests and the format check. Docker must be running, because the API tests start their own Postgres and Kafka. `./mvnw spotless:apply` fixes formatting.

## Decisions

The reasons behind the design are in [docs/decisions](docs/decisions/).
