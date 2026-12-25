#!/usr/bin/env bash
# Shows what Relay does, in about a minute. Uses its own containers and keys, and removes them at the
# end.
#
# Needs Docker, curl, jq, openssl and, for building Relay the first time, JDK 21. With a
# RELAY_GEMINI_API_KEY in .env, it also shows an AI diagnosis.
set -euo pipefail
cd "$(dirname "$0")/.."

export COMPOSE_PROJECT_NAME=relay-demo COMPOSE_PROFILES=app
export COMPOSE_FILE=docker-compose.yml:scripts/demo-compose.yml
RELAY_DB_PASSWORD=$(openssl rand -hex 16)
RELAY_ADMIN_KEY=$(openssl rand -base64 32)
RELAY_ENCRYPTION_KEY=$(openssl rand -base64 32)
RELAY_JWT_KEY=$(openssl rand -base64 32)
export RELAY_DB_PASSWORD RELAY_ADMIN_KEY RELAY_ENCRYPTION_KEY RELAY_JWT_KEY

if [ -t 1 ]; then bold=$'\e[1m' dim=$'\e[2m' green=$'\e[32m' red=$'\e[31m' off=$'\e[0m'
else bold='' dim='' green='' red='' off=''; fi

finish() {
  local result=$?
  if [ "$result" -ne 0 ]; then
    echo "${red}The demo stopped early. The end of Relay's log:${off}"
    docker compose logs --no-log-prefix --tail 20 relay || true
  fi
  echo "${dim}Removing the demo's containers${off}"
  docker compose down --volumes --timeout 1 > /dev/null 2>&1 || true
  exit "$result"
}
trap finish EXIT

step() { printf '\n%s%s%s\n' "$bold" "$1" "$off"; }
say() { printf '  %s\n' "$1"; }

# post <url> <key> <body> [more curl arguments]
post() {
  curl -fsS -X POST "$1" -H "Authorization: Bearer $2" -H "Content-Type: application/json" \
    -d "$3" "${@:4}"
}
get() { curl -sS "$relay$1" -H "Authorization: Bearer $key"; }

# answer <path> <status> [scenario state needed] [next state]
answer() {
  post "$subscriber/__admin/mappings" none "$(jq -n --arg url "$1" --argjson status "$2" \
    --arg from "${3:-}" --arg to "${4:-}" '
    {request: {method: "POST", url: $url}, response: {status: $status}}
    + if $from == "" then {} else
        {scenarioName: $url, requiredScenarioState: $from, newScenarioState: $to} end')" > /dev/null
}

# endpoint <path> <event type>: registers a subscriber and prints its ID
endpoint() {
  post "$relay/v1/endpoints" "$key" "$(jq -n --arg path "$1" --arg type "$2" \
    '{url: "http://subscriber:8080\($path)", eventTypes: [$type]}')" | jq -er .id
}

# send <idempotency key> <event type>: sends an event and prints its ID
send() {
  post "$relay/v1/events" "$key" "{\"type\": \"$2\", \"payload\": {\"orderId\": 42}}" \
    -H "Idempotency-Key: $1" | jq -er .id
}

# attempts <event ID>: every attempt for this event, one per line
attempts() {
  local names delivery endpoint
  names=$(get "/v1/endpoints?size=100" | jq -c '[.items[] | {(.id): .url | split("/") | last}] | add')
  get "/v1/deliveries?size=100" \
    | jq -r --arg event "$1" '.items[] | select(.eventId == $event) | "\(.id) \(.endpointId)"' \
    | while read -r delivery endpoint; do
      get "/v1/deliveries/$delivery/attempts" \
        | jq -r --argjson names "$names" --arg endpoint "$endpoint" '.items[]
          | "\($names[$endpoint])\tattempt \(.attemptNumber)\t\(.error // "Delivered")"'
    done | sort | awk -F '\t' '{ printf "  %-10s %s  %s\n", $1, $2, $3 }'
}
delivered() { [ "$(attempts "$1" | grep -c Delivered)" -eq "$2" ]; }
failed() { [ "$(attempts "$1" | grep -c attempt)" -ge "$2" ]; }
diagnosed() { get "/v1/endpoints/$broken/diagnosis" | jq -e .summary > /dev/null; }

# wait_until <seconds> <command>: succeeds as soon as the command does
wait_until() {
  local tries=$(($1 * 2))
  shift
  until "$@"; do
    tries=$((tries - 1))
    [ "$tries" -gt 0 ] || return 1
    sleep 0.5
  done
}

jar=$(ls -t target/relay-*.jar 2> /dev/null | head -1 || true)
if [ -z "$jar" ] || [ -n "$(find src/main pom.xml -newer "$jar" | head -1)" ]; then
  step "Building Relay (only the first time and after changes)"
  ./mvnw -q clean package -DskipTests
fi

step "Starting Relay with its own Postgres, Kafka and Redis"
docker compose --progress quiet up --build --detach --wait
relay=http://$(docker compose port relay 8080)
subscriber=http://$(docker compose port subscriber 8080)
token=$(post "$relay/admin/token" "$RELAY_ADMIN_KEY" '' | jq -er .token)
key=$(post "$relay/admin/tenants" "$token" '{"name": "Demo shop"}' | jq -er .apiKey.key)
say "Ready at $relay"

step "1. One event goes to every subscriber"
answer /shipping 200
answer /billing 200
answer /emails 503 Started recovered
answer /emails 200 recovered recovered
for name in shipping billing emails; do endpoint "/$name" order.created > /dev/null; done
event=$(send order-42 order.created)
say "Sent order.created. Three subscribers want it, and one of them is briefly down."
wait_until 20 failed "$event" 3
attempts "$event"

step "2. The same event sent twice is only delivered once"
[ "$(send order-42 order.created)" = "$event" ] || { say "Got a different event"; exit 1; }
say "Sent it again with the same Idempotency-Key and got the same event back."

step "3. A failed delivery is repeated until it works"
say "Waiting for the retry, 5 to 10 seconds after the failure"
wait_until 30 delivered "$event" 3
attempts "$event"

step "4. Subscribers can check that a delivery is genuine"
curl -fsS "$subscriber/__admin/requests" | jq -r '
  [.requests[].request | select(.url == "/billing")][0].headers
  | "  Relay-Event-Id:  \(.["Relay-Event-Id"])\n  Relay-Signature: \(.["Relay-Signature"][0:40])..."'

step "5. An endpoint that keeps failing gets an explanation"
answer /inventory 401
broken=$(endpoint /inventory order.cancelled)
for i in 1 2 3 4 5; do last=$(send "cancel-$i" order.cancelled); done
wait_until 20 failed "$last" 1
say "Sent five events to an endpoint that always answers 401."
if [ -z "$(docker compose exec -T relay printenv RELAY_GEMINI_API_KEY)" ]; then
  say "Its status is now $(get "/v1/endpoints/$broken" | jq -r .status)."
  say "${dim}Put a RELAY_GEMINI_API_KEY into .env to see the AI's explanation here.${off}"
elif wait_until 45 diagnosed; then
  say "The AI only sees status codes and times, never the payload, the URL or a secret. It says:"
  get "/v1/endpoints/$broken/diagnosis" \
    | jq -r '"", .summary, .likelyCause, (.nextSteps[] | "- " + .)' | fold -s -w 90 | sed 's/^/  /'
else
  say "The AI didn't answer in time. Relay tries again later; deliveries don't wait for it."
fi

printf '\n%sThat was Relay.%s\n' "$green" "$off"
if [ -t 0 ] && [ -t 1 ]; then
  say "It keeps running until you press Enter. To try it yourself:"
  say "curl $relay/v1/deliveries -H 'Authorization: Bearer $key'"
  read -r
fi
