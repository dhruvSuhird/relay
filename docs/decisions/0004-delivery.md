# Milestone 3: Delivery

**Two steps, two topics.** Fan-out turns one event into one delivery per endpoint. A separate worker sends each one. A slow endpoint then delays only deliveries, never the reading of new events.

**No second outbox.** Fan-out saves the delivery rows, sends them to Kafka, and only then marks the event as handled. After a crash Kafka hands over the same event again, so the event itself is the retry. The unique key on event and endpoint stops a second row, and a repeated Kafka message finds nothing left to send.

**A worker claims a delivery before sending it.** The claim and the result are two short transactions, and no database connection is held while waiting for the subscriber. If a worker dies, its claim expires after 30 seconds and another worker sends the delivery again. The lost attempt is recorded as "unknown".

**At least once, even to subscribers.** After a crash in the middle of a request, nobody can know whether it arrived. Sending again is safer than losing it. `Relay-Event-Id` stays the same, so subscribers can ignore repeats.

**The endpoint ID is the Kafka key.** One endpoint's deliveries are sent one at a time and in order. The cost is that a slow endpoint delays the others in its partition. The circuit breaker in Milestone 5 limits that.

**The signature covers the timestamp and the exact body.** Without the timestamp, a captured request could be sent again later. Signing the exact bytes matters because rebuilding the JSON can change its spacing. The event type is inside the body, so it is signed too.

**Private addresses are checked when connecting.** Checking a name earlier isn't enough: DNS can answer with a public address first and a private one later. The HTTP client's own lookup step refuses private addresses, so the address that was checked is the one that is used. Redirects aren't followed, because they could lead inside as well.

**10 seconds for the whole attempt, and only the status counts.** A limit on each read isn't enough, because a subscriber could send its headers one byte at a time forever. Once the status is known, Relay hangs up without reading the body, so a slow or broken body can't turn a success into a failure.

**A new connection for every attempt.** Reusing one that the subscriber has just closed would look like a failure. The cost is a TLS handshake each time.

**Broken messages are skipped; outages are waited out.** A message that isn't valid JSON will never work and would block everything behind it, including other tenants. The same goes for a signing secret that can't be decrypted, so that is recorded as a failed attempt. A database outage ends, so those messages are retried.

**Known gaps.** Failed deliveries wait for the Milestone 4 scheduler. Once retries exist, a retried event can arrive after a later one.
