package dev.relay.ratelimit;

import dev.relay.ratelimit.RateLimitProperties.Limit;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Keeps one tenant from using up what all tenants share. */
@Service
public class RateLimiter {

  private final TokenBuckets buckets;
  private final BucketConfiguration requests;
  private final BucketConfiguration deliveries;

  RateLimiter(TokenBuckets buckets, RateLimitProperties limits) {
    this.buckets = buckets;
    this.requests = bucket(limits.requests());
    this.deliveries = bucket(limits.deliveries());
  }

  /** Counts one API request. Empty when it is allowed, or else how long to wait. */
  public Optional<Duration> waitBeforeRequest(UUID tenantId) {
    return buckets
        .take("relay:requests:" + tenantId, requests)
        .filter(result -> !result.isConsumed())
        .map(result -> Duration.ofNanos(result.getNanosToWaitForRefill()));
  }

  /** Counts one delivery. False when it has to wait. */
  public boolean allowDelivery(UUID tenantId) {
    return buckets
        .take("relay:deliveries:" + tenantId, deliveries)
        .map(ConsumptionProbe::isConsumed)
        .orElse(true);
  }

  /** Greedy refill adds tokens one by one, not all of them at the end of each second. */
  private static BucketConfiguration bucket(Limit limit) {
    return BucketConfiguration.builder()
        .addLimit(bandwidth ->
            bandwidth
                .capacity(limit.burst())
                .refillGreedy(limit.perSecond(), Duration.ofSeconds(1)))
        .build();
  }
}
