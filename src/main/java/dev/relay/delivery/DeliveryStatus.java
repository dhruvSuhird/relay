package dev.relay.delivery;

enum DeliveryStatus {
  PENDING,
  IN_FLIGHT,
  SUCCEEDED,
  /** The last attempt failed. Milestone 4 adds the scheduler that tries again. */
  RETRY_SCHEDULED,
  /** Relay has given up. */
  DEAD
}
