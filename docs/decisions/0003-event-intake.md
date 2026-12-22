# Milestone 2: Event intake

**Transactional outbox.** Writing to Postgres and then to Kafka can fail halfway: the event is saved but never sent, or sent but never saved. Instead, the event and an outbox row are saved in one Postgres transaction, and a relay copies outbox rows to Kafka afterwards. A Kafka outage only delays events. The cost is an extra table and up to about half a second of delay.

**At least once, not exactly once.** A row is marked published after Kafka confirms it. If the app dies between those two steps, the event is sent again. The other order would lose events. Consumers must ignore event IDs they have already seen.

**Polling, not change data capture.** A tool like Debezium reads the database log and reacts faster, but it is another service to run. Polling a small partial index every 500 ms is enough here.

**One relay publishes at a time.** Each batch takes a Postgres advisory lock. Two relays working in parallel would mix up the order of a tenant's events. If an instance dies, Postgres releases its lock and another takes over. The cost is that more instances don't publish faster.

**A failing tenant doesn't block the others.** The relay always starts with the oldest rows, so 100 events stuck behind one broken partition would stop everyone. After a failure it skips that tenant for the rest of the run, unless all of Kafka is down.

**Confirmed means on more than one broker.** `acks=all` alone lets a single broker confirm when the others have fallen behind. The topic also requires all copies but one, so with three copies an event is on at least two brokers.

**`ON CONFLICT DO NOTHING`, not check-then-insert.** Two identical requests can arrive together and both pass a check. The unique index on tenant and key decides instead, and a test sends 20 at once.

**422 when a key is reused for different content.** Returning the old event would hide a bug in the caller. Contents are compared as `jsonb`, so spacing and key order don't matter.

**The payload stays out of Kafka.** Messages hold only IDs, the type and the time. Customer data lives in one place, and the delivery worker reads it from Postgres.

**Payloads that would change are refused.** Half an emoji would be stored as `?`, and `1e100000` would be written out as 100,001 digits. Both are valid JSON, but the subscriber wouldn't get what was sent, so intake answers 400.

**The tenant ID is the Kafka key.** One tenant's events share a partition, which keeps them in order. A very busy tenant can overload its partition.

**Plain SQL here, JPA elsewhere.** Conflict handling and locks depend on the exact statement. The cost is two styles of data access.

**Known gaps.** Published outbox rows are never deleted. Order is best effort: an event that fails and is retried can arrive after a later one.
