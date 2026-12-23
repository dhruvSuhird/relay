package dev.relay.delivery;

import java.time.Instant;
import java.util.UUID;

/** A worker's right to send one delivery. The time identifies which worker's claim it is. */
record Claim(UUID deliveryId, UUID eventId, UUID endpointId, Instant claimedAt) {}
