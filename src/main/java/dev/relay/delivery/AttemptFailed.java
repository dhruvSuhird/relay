package dev.relay.delivery;

import java.util.UUID;

/** Published inside the app after an attempt that reached for the endpoint and failed is saved. */
public record AttemptFailed(UUID tenantId, UUID endpointId) {}
