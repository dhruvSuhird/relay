// Sends events at a fixed rate, whether or not Relay keeps up. If k6 waited for Relay instead, a slow
// Relay would get less load and look better than it is.
import exec from "k6/execution";
import http from "k6/http";

const RELAY = "http://relay:8080";
const RATE = Number(__ENV.RATE);
const DURATION = Number(__ENV.DURATION);
const NAME = __ENV.NAME;
// Relay allows each tenant 50 requests per second, so the load comes from many.
const TENANTS = 50;
// One per endpoint of a tenant. "broken" means an error for half of the tenants and no answer for the
// other half.
const PATHS = (__ENV.PATHS || "ok").split(",");

export const options = {
  scenarios: {
    events: {
      executor: "constant-arrival-rate",
      rate: RATE,
      timeUnit: "1s",
      duration: `${DURATION}s`,
      preAllocatedVUs: 400,
      gracefulStop: "15s",
    },
  },
  // Uses every instance of Relay, not only the first one.
  dns: { ttl: "1s", select: "roundRobin" },
  // Without a threshold, k6 would not show the numbers for the events alone.
  thresholds: { "http_req_duration{scenario:events}": ["p(95)>=0"] },
  summaryTrendStats: ["med", "p(95)", "max"],
};

function post(path, key, body, headers = {}) {
  return http.post(`${RELAY}${path}`, JSON.stringify(body), {
    headers: { Authorization: `Bearer ${key}`, "Content-Type": "application/json", ...headers },
  });
}

function created(response) {
  if (response.status !== 200 && response.status !== 201) {
    exec.test.abort(`Preparing failed with ${response.status}: ${response.body}`);
  }
  return response.json();
}

function place(path, tenant) {
  if (path !== "broken") {
    return path;
  }
  return tenant % 2 === 0 ? "failing" : "hanging";
}

export function setup() {
  const { token } = created(post("/admin/token", __ENV.RELAY_ADMIN_KEY, {}));
  const keys = [];
  for (let i = 0; i < TENANTS; i++) {
    const { key } = created(post("/admin/tenants", token, { name: `${NAME} ${i}` })).apiKey;
    PATHS.forEach((path, n) =>
      created(
        post("/v1/endpoints", key, {
          url: `http://subscriber:8080/${place(path, i)}/${NAME}/${i}-${n}`,
          eventTypes: ["order.created"],
        }),
      ),
    );
    keys.push(key);
  }
  return keys;
}

export default function (keys) {
  const n = exec.scenario.iterationInTest;
  const response = post(
    "/v1/events",
    keys[n % keys.length],
    { type: "order.created", payload: { sentAt: Date.now(), orderId: n, currency: "EUR", total: 42.5 } },
    { "Idempotency-Key": `${NAME}-${n}` },
  );
  // run.sh reads these lines to find out which events must arrive.
  console.log(response.status === 202 ? `accepted ${response.json("id")}` : `refused ${response.status}`);
}

// Only the requests that send events, without those that prepared the tenants.
export function handleSummary({ metrics }) {
  const time = metrics["http_req_duration{scenario:events}"];
  return {
    stdout: JSON.stringify({
      p50: time.values.med,
      p95: time.values["p(95)"],
      max: time.values.max,
      notSent: metrics.dropped_iterations ? metrics.dropped_iterations.values.count : 0,
    }),
  };
}
