package dev.relay.ingest;

import java.time.Instant;
import java.util.UUID;

/**
 * @param replayed true when this idempotency key was used before, so nothing new was saved
 */
record AcceptedEvent(UUID id, String type, Instant createdAt, boolean replayed) {}
