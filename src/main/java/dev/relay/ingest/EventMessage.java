package dev.relay.ingest;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * What Kafka carries for each event. The payload is left out on purpose: messages stay small, and
 * customer data lives only in Postgres.
 *
 * <p>Delivery is at least once, so consumers must ignore an {@code eventId} they have already seen.
 */
public record EventMessage(UUID eventId, UUID tenantId, String type, Instant createdAt) {

  /** Turns an incomplete message into a parse error instead of a surprise later on. */
  public EventMessage {
    Objects.requireNonNull(eventId);
    Objects.requireNonNull(tenantId);
    Objects.requireNonNull(type);
    Objects.requireNonNull(createdAt);
  }
}
