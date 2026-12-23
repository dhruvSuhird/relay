package dev.relay.delivery;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param claimTimeout how long a worker may hold a delivery before it counts as dead
 * @param allowPrivateAddresses also deliver to localhost and private networks; for local
 *     development only
 */
@ConfigurationProperties("relay.delivery")
record DeliveryProperties(
    Duration connectTimeout,
    Duration totalTimeout,
    Duration claimTimeout,
    boolean allowPrivateAddresses) {

  DeliveryProperties {
    // Otherwise a second worker could take over while the first is still waiting for an answer.
    if (claimTimeout.compareTo(totalTimeout.multipliedBy(2)) < 0) {
      throw new IllegalArgumentException(
          "relay.delivery.claim-timeout must be at least twice relay.delivery.total-timeout");
    }
  }
}
