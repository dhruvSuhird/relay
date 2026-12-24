package dev.relay.delivery;

import java.time.Instant;
import java.util.UUID;

/**
 * A worker's right to send one delivery.
 *
 * @param claimedAt also identifies which worker's claim it is
 * @param replayed whether the delivery was dead before and someone asked for it again
 */
record Claim(UUID deliveryId, UUID eventId, UUID endpointId, Instant claimedAt, boolean replayed) {}
