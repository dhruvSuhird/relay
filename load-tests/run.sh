#!/usr/bin/env bash
# Measures Relay's Docker image in its own containers and writes the numbers to a file.
#
#   load-tests/run.sh intake     the most events per second that Relay can take
#   load-tests/run.sh delivery   how long an event needs to reach its subscriber
#   load-tests/run.sh failing    the same while 1 of every 5 subscribers fails
#   load-tests/run.sh recovery   two instances, subscriber down for 10 minutes (takes 30 minutes)
#
# Needs Docker, jq, openssl and a jar (./mvnw package). Settings, all optional:
#   RATE     events per second; not for intake
#   OUTAGE   seconds without a subscriber in recovery
#   RESULTS  folder for the results
#   WATCH=1  also starts the dashboard, on http://localhost:3001
set -euo pipefail
cd "$(dirname "$0")/.."

scenario=${1:-}
case "$scenario" in intake | delivery | failing | recovery) ;; *) sed -n '2,14p' "$0" >&2; exit 2 ;; esac

results=${RESULTS:-load-tests/results}
mkdir -p "$results"
output=$results/$scenario-$(date +%Y%m%d-%H%M%S).json
work=$(mktemp -d)

export COMPOSE_PROJECT_NAME=relay-load
export COMPOSE_FILE=docker-compose.yml:load-tests/compose.yml
export COMPOSE_PROFILES=app${WATCH:+,monitoring}
RELAY_DB_PASSWORD=$(openssl rand -hex 16)
RELAY_ADMIN_KEY=$(openssl rand -base64 32)
RELAY_ENCRYPTION_KEY=$(openssl rand -base64 32)
RELAY_JWT_KEY=$(openssl rand -base64 32)
export RELAY_DB_PASSWORD RELAY_ADMIN_KEY RELAY_ENCRYPTION_KEY RELAY_JWT_KEY

finish() {
  local result=$?
  [ "$result" -eq 0 ] || docker compose logs --no-log-prefix --tail 20 relay >&2 || true
  docker compose --profile '*' down --volumes --timeout 1 > /dev/null 2>&1 || true
  rm -rf "$work"
  exit "$result"
}
trap finish EXIT

# send <name> <events per second> <seconds> [paths]: sends events and keeps what k6 measured
send() {
  docker compose run --rm --no-TTY -e NAME="$1" -e RATE="$2" -e DURATION="$3" -e PATHS="${4:-ok}" \
    k6 run --quiet --log-format raw /events.js > "$work/$1.json" 2> "$work/$1.log" < /dev/null \
    || { tail -5 "$work/$1.log" >&2; return 1; }
  awk '$1 == "accepted" { print $2 }' "$work/$1.log" > "$work/$1.accepted"
}

# arrivals <name>: what healthy subscribers got: event, path, time of arrival, milliseconds it took.
# Only for events that Relay confirmed, because only those are promised to arrive.
arrivals() {
  docker compose exec -T subscriber cat /tmp/arrivals.log > "$work/arrivals.log"
  awk -v path="/ok/$1/" 'NR == FNR { accepted[$1]; next }
    $2 == 200 && index($3, path) == 1 && $4 in accepted { print $4, $3, $1, $1 * 1000 - $5 }
  ' "$work/$1.accepted" "$work/arrivals.log" > "$work/$1.arrived"
}

# missing <name> <endpoints>: how many deliveries haven't arrived, not even once
missing() {
  echo $(($(wc -l < "$work/$1.accepted") * $2 - $(cut -d ' ' -f 1,2 "$work/$1.arrived" | sort -u | wc -l)))
}

# wait_for <name> <endpoints> <seconds>: waits until everything has arrived
wait_for() {
  local end=$((SECONDS + $3))
  while arrivals "$1" && [ "$(missing "$1" "$2")" -gt 0 ]; do
    [ "$SECONDS" -lt "$end" ] || return 1
    sleep 2
  done
}

# percentile <file with one number per line> <percent>
percentile() {
  sort -n "$1" | awk -v p="$2" '{ v[NR] = $1 } END { i = int((NR * p + 99) / 100); print NR ? v[i] : "null" }'
}

# report <name> <events per second> <endpoints>: what k6 and the subscribers saw, as JSON
report() {
  cut -d ' ' -f 4 "$work/$1.arrived" > "$work/times"
  local missing
  missing=$(missing "$1" "$3")
  jq -c --argjson rate "$2" \
    --argjson accepted "$(wc -l < "$work/$1.accepted")" \
    --argjson refused "$(grep -c '^refused' "$work/$1.log" || true)" \
    --argjson expected "$(($(wc -l < "$work/$1.accepted") * $3))" \
    --argjson missing "$missing" \
    --argjson arrived "$(wc -l < "$work/$1.arrived")" \
    --argjson p50 "$(percentile "$work/times" 50)" \
    --argjson p95 "$(percentile "$work/times" 95)" \
    '{rate: $rate, accepted: $accepted, refused: $refused, notSent, answerMs: {p50, p95, max},
      deliveries: {expected: $expected, missing: $missing, duplicates: ($arrived + $missing - $expected)},
      deliveryMs: {p50: $p50, p95: $p95}}' "$work/$1.json"
}

save() {
  jq -n --arg scenario "$scenario" --arg commit "$(git describe --always --dirty 2> /dev/null || echo unknown)" \
    --arg machine "$(sysctl -n machdep.cpu.brand_string 2> /dev/null || uname -m)" \
    --arg load "$load_before" --argjson docker "$(docker info --format '{"cpus": {{.NCPU}}, "memory": {{.MemTotal}}}')" \
    --argjson result "$1" \
    '{scenario: $scenario, commit: $commit, machine: $machine, docker: $docker,
      loadBefore: ($load | tonumber), result: $result}' > "$output"
  echo "Saved to $output"
}

load_before=$(uptime | sed 's/.*averages*: *//; s/[ ,].*//')
echo "Load of this machine before the test: $load_before. Close heavy apps if it is above 3."
echo "Starting Relay"
if [ "$scenario" = recovery ]; then instances=2; else instances=1; fi
docker compose --progress quiet up --build --detach --wait --scale relay=$instances

echo "Warming up"
for rate in 50 200 200; do
  send "warmup-$rate-$SECONDS" "$rate" 15
done
sleep 10

# try <name> <events per second>: one step of the search
try() {
  send "$1" "$2" 20
  # Also makes sure that nothing is left over for the next step.
  wait_for "$1" 1 300 || { echo "Events are missing" >&2; return 1; }
  # If a backlog grows while events come in, the later ones take longer and longer to arrive.
  report "$1" "$2" 1 | jq -c '. + {passed: (.refused == 0 and .notSent == 0
    and .answerMs.p95 < 100 and .deliveryMs.p95 < 2000)}' > "$work/step"
  jq -r '"  \(.rate)/s: \(if .passed then "ok" else "too much" end). 95% were answered in " +
    "\(.answerMs.p95 | round) ms and arrived in \(.deliveryMs.p95 | round) ms. " +
    "Errors: \(.refused), not sent: \(.notSent)"' "$work/step"
  cat "$work/step" >> "$work/steps"
}

# Doubles the rate until Relay can't keep up, then searches between the last two. A rate has to fail
# twice, because anything else that runs on a laptop can make it stall for a second.
intake() {
  local good=0 bad=0 rate=200
  while [ "$bad" -eq 0 ] || [ $((bad - good)) -gt 25 ]; do
    try "at$rate" "$rate"
    [ "$(jq .passed "$work/step")" = true ] || try "again$rate" "$rate"
    if [ "$(jq .passed "$work/step")" = true ]; then good=$rate; else bad=$rate; fi
    if [ "$bad" -eq 0 ]; then rate=$((rate * 2)); else rate=$(((good + bad) / 2)); fi
  done
  save "$(jq -sc --argjson best "$good" '{eventsPerSecond: $best, steps: .}' "$work/steps")"
  echo "Relay kept up with $good events per second"
}

delivery() {
  send delivery "${RATE:-100}" 60
  wait_for delivery 1 60 || true
  save "$(report delivery "${RATE:-100}" 1)"
  jq .result "$output"
}

# Each tenant has five endpoints, and one of them is broken.
failing() {
  send failing "${RATE:-20}" 60 ok,ok,ok,ok,broken
  wait_for failing 4 60 || true
  save "$(report failing "${RATE:-20}" 4)"
  jq .result "$output"
}

recovery() {
  local outage=${OUTAGE:-600} back sending
  send recovery "${RATE:-10}" $((outage + 120)) &
  sending=$!
  sleep 60
  echo "Stopping the subscriber for $outage seconds"
  docker compose stop subscriber > /dev/null 2>&1
  sleep "$outage"
  docker compose start subscriber > /dev/null 2>&1
  back=$(date +%s)
  echo "The subscriber is back"
  wait "$sending"
  # The longest pause that a delivery can be in by then is 13.5 minutes.
  wait_for recovery 1 1500 || true
  # Leaves time for a second delivery of the same event.
  sleep 30
  arrivals recovery
  save "$(report recovery "${RATE:-10}" 1 | jq -c --argjson outage "$outage" \
    --argjson last "$(awk -v back="$back" '$3 > last { last = $3 } END { printf "%.0f", last - back }' "$work/recovery.arrived")" \
    '. + {outageSeconds: $outage, lastArrivalAfterSeconds: $last}')"
  jq .result "$output"
}

"$scenario"
