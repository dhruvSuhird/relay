# Milestone 7: Observability

**Metrics for totals, logs for single events.** Metrics answer "how many" and "how fast", and they stay small however many tenants there are. No metric has a tenant or endpoint ID, because each value would become its own time series, without a limit. Questions about one tenant or one event are for the logs. The cost is having two places to look.

**The event ID connects all log lines.** It is already in every Kafka message and every delivery, so nothing new had to be passed on. Searching for it shows when the event was accepted, each attempt with its result, and what happens next. Each API request also gets its own ID, which the response returns in `Relay-Request-Id`. An ID sent by the caller is ignored, because it could contain anything.

**A thread must forget the IDs after each message.** Kafka listeners handle one message after another on the same thread. Without clearing, a line about one tenant's event could carry another tenant's ID. The listener doesn't clear them itself, because Spring logs a failed message only after the listener has returned, and that line needs the IDs most.

**JSON in the container, plain text on a laptop.** Log tools can search JSON by field, but people can't read it well. Spring Boot can write both, so this is one setting in the image. Relay never logs payloads, secrets, keys or endpoint URLs. A URL can contain a password. Spring's own debug logging, which is off, would show payloads and URLs.

**Events are counted after their transaction has ended.** Counting inside it would include events that were rolled back. That is why the transaction moved to its own class, `EventStore`.

**Prometheus fetches the metrics.** Relay doesn't have to know who watches it, and a failed fetch shows that it is down. The cost is that Prometheus must be able to reach every instance.

**Health and metrics have their own port, 8081.** Metrics show how much traffic Relay has, so they don't belong on the public port. By default, only the same machine can reach 8081. In Compose, the other containers can too. Relay refuses to start if both ports are set to the same number.

**Percentiles are estimates.** Relay counts how many requests took up to 10 ms, 25 ms, 50 ms and so on, and Prometheus calculates p95 from that. Counts from several instances can be added up, which finished percentiles can't. The cost is precision: a p95 between 50 and 100 ms could be anywhere in there. The load tests therefore measure times themselves.

**What is waiting is counted every 5 seconds.** The number of waiting events and due retries comes from the database, so every instance reports the same number, and the dashboard shows the highest instead of the sum. If the count fails, the metric has no value. The last known number would look as if all was well.

**A test compares the dashboard with the metrics.** Grafana shows an empty panel, not an error, when a metric has been renamed.

**No tracing.** Relay is one app, and the event ID already connects its log lines. The cost is that nothing shows how long each step of one event took.

**Known gaps.** There are no alerts, and logs aren't collected in a central place.
