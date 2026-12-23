# Milestone 4: Retries and dead letters

**Retry times live in Postgres.** Kafka can't deliver a message later, and a consumer that waits would block everything behind it in its partition. So a failed delivery gets a `next_retry_at`, and a scheduler looks for due rows every second. A small index covers only the rows that are waiting for a retry, which keeps that search cheap.

**Instances share the work with `FOR UPDATE SKIP LOCKED`.** Every instance runs the scheduler. Each one locks up to 100 due rows and skips rows that another instance has locked, so nobody waits and no row is taken twice. If an instance dies, Postgres releases its locks. The outbox allows only one publisher at a time to keep events in order. Retries have no order to keep, so they can run in parallel.

**A row becomes `PENDING` only after Kafka confirms the message.** If the app dies in between, the row is still due and is queued again. The worker claims a delivery before sending it, so it ignores the second message. While Kafka is down, no attempts are used up.

**Each pause is three times the last one, minus a random part.** The pauses start at 10 seconds and grow to 6 hours. A short problem is over quickly, and a subscriber that is down for hours isn't flooded. Without the random part (jitter), everything that failed together would come back at the same second and could knock the subscriber over again (a thundering herd). At most half is taken off, so a retry never follows almost immediately.

**Ten attempts, over 7.5 to 15 hours.** That covers an outage overnight. All failures are retried, including 401 and 404, because they often come from a bad deployment that gets fixed. The cost is up to nine wasted requests to an endpoint that is gone for good. An attempt whose worker died counts too. Otherwise, a delivery that crashes Relay every time would be sent forever.

**Every `DEAD` delivery goes to `relay.dead-letter`.** That includes deliveries whose endpoint was paused or deleted, so there is one simple rule: given up means it is in the topic. The row remembers whether it was reported, so a crash can cause a second report but never a missing one. Messages contain IDs and the last error, never the payload.

**A replay gives a dead delivery ten new attempts.** Attempt numbers keep counting, so the log shows the whole story. The status is checked and changed in one statement, so two replays at once start only one.

**Known gaps.** An endpoint that times out holds up others in its Kafka partition for 10 seconds per attempt, and retries make that more frequent. The circuit breaker in Milestone 5 limits it. A retried event can arrive after a newer one.
