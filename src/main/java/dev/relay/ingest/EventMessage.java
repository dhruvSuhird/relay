package dev.relay.ingest;

import java.time.Instant;
import java.util.UUID;

/**
 * What Kafka carries for each event. The payload is left out on purpose: messages stay small, and
 * customer data lives only in Postgres.
 *
 * <p>Delivery is at least once, so consumers must ignore an {@code eventId} they have already seen.
 */
public record EventMessage(UUID eventId, UUID tenantId, String type, Instant createdAt) {

  public static final String TOPIC = "relay.events";
}
