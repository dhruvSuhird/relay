#!/usr/bin/env bash
# Starts the Docker image with everything it needs and sends one event through it. The subscriber
# fails the first time, so the event only arrives if the retry works too. Another one always fails,
# and a fake Google explains why.
#
# Needs Docker, curl, jq, openssl and a jar (./mvnw package). Uses its own containers and keys, and
# removes them at the end.
set -euo pipefail
cd "$(dirname "$0")/.."

export COMPOSE_PROJECT_NAME=relay-smoke COMPOSE_PROFILES=app
export COMPOSE_FILE=docker-compose.yml:scripts/smoke-compose.yml
RELAY_DB_PASSWORD=$(openssl rand -hex 16)
RELAY_ADMIN_KEY=$(openssl rand -base64 32)
RELAY_ENCRYPTION_KEY=$(openssl rand -base64 32)
RELAY_JWT_KEY=$(openssl rand -base64 32)
export RELAY_DB_PASSWORD RELAY_ADMIN_KEY RELAY_ENCRYPTION_KEY RELAY_JWT_KEY

finish() {
  local result=$?
  if [ "$result" -ne 0 ]; then
    echo "FAILED. The end of Relay's log:"
    docker compose logs --no-log-prefix --tail 60 relay || true
  fi
  docker compose down --volumes --timeout 1 > /dev/null 2>&1 || true
  exit "$result"
}
trap finish EXIT

fail() {
  echo "$1" >&2
  exit 1
}

# post <url> <key> <body> [more curl arguments]
post() {
  curl -fsS -X POST "$1" -H "Authorization: Bearer $2" -H "Content-Type: application/json" \
    -d "$3" "${@:4}"
}

echo "Starting Relay"
docker compose --progress quiet up --build --detach --wait
relay=http://$(docker compose port relay 8080)
subscriber=http://$(docker compose port subscriber 8080)

echo "Preparing a subscriber that answers 503 once and then 200"
stub() {
  post "$subscriber/__admin/mappings" none "$(jq -n --arg from "$1" --arg to "$2" --argjson status "$3" '{
    scenarioName: "recovers", requiredScenarioState: $from, newScenarioState: $to,
    request: {method: "POST", url: "/hooks"}, response: {status: $status}}')" > /dev/null
}
stub Started working 503
stub working working 200

post "$subscriber/__admin/mappings" none '{
  "request": {"method": "POST", "url": "/broken"}, "response": {"status": 503}}' > /dev/null
answer='{"summary": "It answers 503.", "likelyCause": "It is down.", "nextSteps": ["Start it."]}'
post "$subscriber/__admin/mappings" none "$(jq -n --arg answer "$answer" '{
  request: {method: "POST", urlPathPattern: "/google/.*"},
  response: {status: 200, headers: {"Content-Type": "application/json"}, jsonBody: {candidates: [
    {content: {role: "model", parts: [{text: $answer}]}, finishReason: "STOP", index: 0}]}}}')" > /dev/null

echo "Creating a tenant and two endpoints"
token=$(post "$relay/admin/token" "$RELAY_ADMIN_KEY" '' | jq -er .token)
key=$(post "$relay/admin/tenants" "$token" '{"name": "Smoke test"}' | jq -er .apiKey.key)
secret=$(post "$relay/v1/endpoints" "$key" \
  '{"url": "http://subscriber:8080/hooks", "eventTypes": ["order.created"]}' | jq -er .signingSecret)

broken=$(post "$relay/v1/endpoints" "$key" \
  '{"url": "http://subscriber:8080/broken", "eventTypes": ["order.failed"]}' | jq -er .id)

echo "Sending five events to the endpoint that always fails"
for i in 1 2 3 4 5; do
  post "$relay/v1/events" "$key" '{"type": "order.failed", "payload": {"orderId": 7777}}' \
    -H "Idempotency-Key: broken-$i" > /dev/null
done

echo "Sending an event"
event=$(post "$relay/v1/events" "$key" '{"type": "order.created", "payload": {"orderId": 42}}' \
  -H "Idempotency-Key: smoke-1" | jq -er .id)

# The first retry comes after 5 to 10 seconds.
delivery='{}'
for _ in $(seq 60); do
  delivery=$(curl -fsS "$relay/v1/deliveries" -H "Authorization: Bearer $key" \
    | jq -c --arg event "$event" 'first(.items[] | select(.eventId == $event)) // {}')
  [ "$(jq -r .status <<< "$delivery")" = SUCCEEDED ] && break
  sleep 0.5
done
jq -e '.status == "SUCCEEDED" and .attemptCount == 2' <<< "$delivery" > /dev/null \
  || fail "Expected a success on the second attempt, but got: $delivery"

echo "Checking what the subscriber received"
all=$(curl -fsS "$subscriber/__admin/requests" | jq '[.requests[].request]')
requests=$(jq '[.[] | select(.url == "/hooks")]' <<< "$all")
jq -e 'length == 2' <<< "$requests" > /dev/null || fail "Expected 2 requests, got $(jq length <<< "$requests")"
for i in 0 1; do
  header() { jq -r --arg name "$1" --argjson i "$i" '.[$i].headers[$name]' <<< "$requests"; }
  body=$(jq -r --argjson i "$i" '.[$i].body' <<< "$requests")
  [ "$(header Relay-Event-Id)" = "$event" ] || fail "Request $i has the wrong event ID"
  [ "$(jq -c .payload <<< "$body")" = '{"orderId":42}' ] || fail "Request $i has the wrong payload"
  expected=$(printf '%s.%s' "$(header Relay-Timestamp)" "$body" \
    | openssl dgst -sha256 -hmac "$secret" | awk '{print $NF}')
  [ "$(header Relay-Signature)" = "v1=$expected" ] || fail "Request $i has a wrong signature"
done

echo "Checking the diagnosis"
diagnosis='{}'
for _ in $(seq 40); do
  diagnosis=$(curl -sS "$relay/v1/endpoints/$broken/diagnosis" -H "Authorization: Bearer $key")
  jq -e .summary <<< "$diagnosis" > /dev/null && break
  sleep 0.5
done
jq -e '.likelyCause == "It is down." and .basedOn[0].statusCode == 503' <<< "$diagnosis" > /dev/null \
  || fail "Expected a diagnosis, but got: $diagnosis"
asked=$(curl -fsS "$subscriber/__admin/requests" \
  | jq '[.requests[].request | select(.url | startswith("/google/")) | .body]')
jq -e 'length == 1' <<< "$asked" > /dev/null || fail "Google was asked $(jq length <<< "$asked") times"
grep -qE '7777|order\.failed|subscriber|Smoke test' <<< "$asked" && fail "Google got something private"

echo "Checking the logs"
# Every line that has the event's ID, which must be enough to see what happened to it.
story=$(docker compose logs --no-log-prefix relay | jq -Rc --arg event "$event" \
  'fromjson? | select(.eventId == $event) | {message, requestId, tenantId, endpointId, deliveryId}')
jq -es '
  (map(select(.message == "Event accepted" and .requestId and .tenantId)) | length == 1) and
  (map(select(.message == "Attempt 1: The endpoint answered 503; now RETRY_SCHEDULED")) | length == 1) and
  (map(select(.message == "Attempt 2: status 200; now SUCCEEDED")) | length == 1) and
  (map(select((.message | startswith("Attempt")) and .tenantId and .endpointId and .deliveryId))
    | length == 2)' <<< "$story" > /dev/null || fail "The logs don't tell the event's story: $story"

echo "Checking the metrics"
metrics=$(docker compose exec -T relay curl -fsS http://localhost:8081/actuator/prometheus)
for line in 'relay_events_accepted_total{result="new"} 6.0' \
  'relay_diagnoses_total{result="done"} 1.0' \
  'relay_delivery_attempts_total{outcome="succeeded"} 1.0'; do
  grep -qxF "$line" <<< "$metrics" || fail "Missing in the metrics: $line"
done
for path in health prometheus; do
  status=$(curl -s -o /dev/null -w '%{http_code}' "$relay/actuator/$path")
  [ "$status" = 401 ] || fail "/actuator/$path answers $status on the public port"
done

echo "PASSED: the event arrived on the second attempt with a correct signature, and the broken endpoint got a diagnosis"
