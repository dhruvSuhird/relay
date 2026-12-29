# Milestone 5: Protecting tenants from each other

**Two limits per tenant: how often and how many at once.** A token bucket allows 50 API requests and 100 deliveries per second. That alone isn't enough: a tenant within its limit but with a subscriber that takes 2 seconds would still occupy Relay. So each tenant also gets at most 10 of an instance's 100 sending slots. The cost is that one slow endpoint can delay the same tenant's other endpoints.

**Token buckets live in Redis.** A bucket fills at a steady rate and holds a small reserve, so short bursts are fine. All instances share the count. The cost is one Redis call per request and per delivery.

**Requests for the same bucket go to Redis together.** Bucket4j reads a bucket and writes it back only if nobody else has changed it in between; otherwise it starts again. Up to v0.8, every request did that for itself. With 100 requests at once, that took about 2,400 attempts instead of 100. Some used up the 100 ms timeout, Relay took that for an outage, and the limit switched itself off. Now one request at a time talks to Redis for each bucket, and takes the waiting ones along: 3 attempts for the same 100. The cost is that when Redis hangs, a request can wait for two timeouts instead of one. Instances still compete with each other, but only one request per instance.

**If Redis is down, everything is allowed.** The limits protect Relay, and refusing events because the protection is broken would be worse than the problem. After a failure, Redis is left alone for a second, so requests don't all wait for a timeout. The slots are in memory and still apply.

**The Kafka listener doesn't wait for the subscriber.** Before, each partition sent one delivery at a time, so one slow endpoint held up all others in its partition. Now the listener claims the delivery in Postgres, hands it to a virtual thread and takes the next message. The cost is that one endpoint's deliveries are no longer sent in order. Retries had already made the order unreliable, and `createdAt` shows it.

**Postgres remembers what is being sent.** Kafka forgets a message once it is handed over, so it can't bring a delivery back after a crash. Instead, the scheduler looks for claims older than 30 seconds, records the lost attempt as "unknown" and sends the delivery again.

**A delivery that has to wait goes back to Postgres.** It becomes due again after a second and uses up no attempt. Each run queues only about 100 per tenant. Otherwise a large backlog would circle between Kafka and Postgres and slow everyone down.

**One circuit breaker per endpoint.** After 5 or more attempts with at least 80% failed, Relay stops sending to that endpoint. Every 10 seconds, one test request finds out whether it works again. The endpoint shows as `FAILING` in the meantime. The breaker is in memory, because each instance only needs its own view. The cost is that each instance has to notice a failing endpoint itself.

**While the breaker is open, a due delivery uses up an attempt without being sent.** If it only waited, deliveries to an endpoint that is gone for good would never end. The cost is that an event due in the few seconds between the recovery and the next test waits for one more pause.

**Fan-out sends to Kafka without waiting for a batch.** By default, the producer holds each message for 5 ms in the hope of more. Fan-out confirms every event before it reads the next one, so that wait alone limited a partition to fewer than 200 events per second. The outbox and the scheduler already send in batches and lose nothing.

**Known gaps.** Ten tenants with slow subscribers can fill all 100 slots of an instance. Requests without a valid key aren't limited; that is a job for a proxy in front of Relay. All tenants have the same limits. Breakers of deleted endpoints stay in memory until a restart. Relay connects to Redis with the first request after a start, and requests that arrive in that moment (up to about 1.5 seconds in a test under load) are not counted.
