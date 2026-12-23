package dev.relay.delivery;

enum DeliveryStatus {
  PENDING,
  IN_FLIGHT,
  SUCCEEDED,
  /** The last attempt failed. {@link RetryScheduler} queues it again when its time comes. */
  RETRY_SCHEDULED,
  /** Relay has given up. Only a replay sends it again. */
  DEAD
}
