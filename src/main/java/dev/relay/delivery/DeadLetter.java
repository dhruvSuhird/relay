package dev.relay.delivery;

import java.util.UUID;

/** What the dead-letter topic says about a delivery. Never the payload: it is private. */
record DeadLetter(
    UUID deliveryId,
    UUID tenantId,
    UUID eventId,
    UUID endpointId,
    int attemptCount,
    Integer lastStatusCode,
    String lastError) {}
