package dev.relay.delivery;

import java.util.UUID;

/** Another worker seems to be sending this delivery. Kafka's error handler tries again shortly. */
class ClaimHeldException extends RuntimeException {

  ClaimHeldException(UUID deliveryId) {
    super("Delivery " + deliveryId + " is already being sent");
  }
}
