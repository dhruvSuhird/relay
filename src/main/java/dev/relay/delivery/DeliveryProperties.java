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
    boolean allowPrivateAddresses,
    Concurrency concurrency,
    Retry retry) {

  /**
   * How many deliveries one instance sends at the same time.
   *
   * @param perTenant the most that one tenant can have
   */
  record Concurrency(int perTenant, int total) {

    Concurrency {
      if (perTenant < 1 || total < perTenant) {
        throw new IllegalArgumentException(
            "relay.delivery.concurrency.per-tenant must be at least 1 and at most total");
      }
    }
  }

  /**
   * @param maxAttempts including the first one
   * @param firstPause the longest pause after the first attempt
   * @param multiplier how much longer each pause is than the last
   */
  record Retry(int maxAttempts, Duration firstPause, int multiplier, Duration maxPause) {

    Retry {
      if (maxAttempts < 1 || multiplier < 1) {
        throw new IllegalArgumentException(
            "relay.delivery.retry.max-attempts and multiplier must be at least 1");
      }
      if (!firstPause.isPositive() || maxPause.compareTo(firstPause) < 0) {
        throw new IllegalArgumentException(
            "relay.delivery.retry.first-pause must be above 0 and at most max-pause");
      }
    }
  }

  DeliveryProperties {
    // Otherwise a second worker could take over while the first is still waiting for an answer.
    if (claimTimeout.compareTo(totalTimeout.multipliedBy(2)) < 0) {
      throw new IllegalArgumentException(
          "relay.delivery.claim-timeout must be at least twice relay.delivery.total-timeout");
    }
  }
}
