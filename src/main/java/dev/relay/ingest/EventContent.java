package dev.relay.ingest;

import java.time.Instant;
import java.util.UUID;

/**
 * @param payload the event's JSON object, as text
 */
public record EventContent(UUID id, String type, Instant createdAt, String payload) {}
