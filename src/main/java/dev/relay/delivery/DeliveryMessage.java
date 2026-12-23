package dev.relay.delivery;

import java.util.Objects;
import java.util.UUID;

/** Says that a delivery is waiting. The event ID only helps when reading the topic by hand. */
record DeliveryMessage(UUID deliveryId, UUID tenantId, UUID eventId, UUID endpointId) {

  DeliveryMessage {
    Objects.requireNonNull(deliveryId);
    Objects.requireNonNull(tenantId);
    Objects.requireNonNull(endpointId);
  }
}
