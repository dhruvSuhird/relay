package dev.relay.delivery;

import java.util.Objects;
import java.util.UUID;

/** Says that a delivery is waiting. The other two IDs only help when reading the topic by hand. */
record DeliveryMessage(UUID deliveryId, UUID eventId, UUID endpointId) {

  DeliveryMessage {
    Objects.requireNonNull(deliveryId);
  }
}
