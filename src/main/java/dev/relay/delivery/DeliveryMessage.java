package dev.relay.delivery;

import dev.relay.common.logging.LogContext;
import java.util.Objects;
import java.util.UUID;

/** Says that a delivery is waiting. The event ID is only there for the logs. */
record DeliveryMessage(UUID deliveryId, UUID tenantId, UUID eventId, UUID endpointId) {

  DeliveryMessage {
    Objects.requireNonNull(deliveryId);
    Objects.requireNonNull(tenantId);
    Objects.requireNonNull(endpointId);
  }

  LogContext logContext() {
    return LogContext.open()
        .tenant(tenantId)
        .event(eventId)
        .endpoint(endpointId)
        .delivery(deliveryId);
  }
}
