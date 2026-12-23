package dev.relay.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * What one tenant may do. Every tenant has its own buckets.
 *
 * @param requests calls to the API
 * @param deliveries requests that Relay sends to the tenant's endpoints
 */
@ConfigurationProperties("relay.rate-limit")
record RateLimitProperties(Limit requests, Limit deliveries) {

  /**
   * @param perSecond how fast the bucket fills
   * @param burst how much it holds, so how much can happen at once after a quiet time
   */
  record Limit(int perSecond, int burst) {

    Limit {
      if (perSecond < 1 || burst < 1) {
        throw new IllegalArgumentException(
            "relay.rate-limit.*.per-second and burst must be at least 1");
      }
    }
  }
}
