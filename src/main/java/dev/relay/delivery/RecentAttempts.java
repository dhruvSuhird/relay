package dev.relay.delivery;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * What other modules may ask about attempts. Those that never reached for the endpoint are left
 * out, because they say nothing about it: skipped ones, and those whose worker died.
 */
@Service
public class RecentAttempts {

  /**
   * @param statusCode the endpoint's answer, or null if there was none
   * @param failure null if it succeeded
   */
  public record Attempt(Integer statusCode, FailureKind failure, long responseMs, Instant at) {}

  private final DeliveryRepository deliveries;

  RecentAttempts(DeliveryRepository deliveries) {
    this.deliveries = deliveries;
  }

  /** The newest first. */
  public List<Attempt> latest(UUID endpointId, int limit) {
    return deliveries.latestAttempts(endpointId, limit);
  }

  public boolean workedSince(UUID endpointId, Instant time) {
    return deliveries.succeededSince(endpointId, time);
  }
}
