# Relay

A multi-tenant webhook delivery platform in Java 21 and Spring Boot. Apps send Relay an event, and Relay delivers it to every subscriber.

**Status:** Milestone 2 of 8. Relay accepts events and publishes them to Kafka without losing any during an outage. Delivery to subscribers comes next; see [the plan](docs/PLAN.md).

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

To see the event in Kafka:

```sh
docker compose exec -e KAFKA_HEAP_OPTS=-Xmx96m kafka \
  /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic relay.events --from-beginning
```

For Postman, import `postman/relay.postman_collection.json`, set the `adminKey` variable, and run the requests in order. The collection saves the new keys and IDs for you.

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

Lists take `page` (from 0) and `size` (up to 100). Errors use the RFC 7807 problem format.

## Test it

`./mvnw verify` runs all tests and the format check. Docker must be running, because the API tests start their own Postgres and Kafka. `./mvnw spotless:apply` fixes formatting.

## Decisions

The reasons behind the design are in [docs/decisions](docs/decisions/).
