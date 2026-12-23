package dev.relay.delivery;

import dev.relay.delivery.DeliveryRepository.Current;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The two short transactions around an attempt: claim before it, finish after it. Nothing is locked
 * while waiting for the subscriber.
 */
@Component
class DeliveryStore {

  private static final Logger log = LoggerFactory.getLogger(DeliveryStore.class);

  private final DeliveryRepository deliveries;
  private final DeliveryProperties properties;
  private final Clock clock;

  DeliveryStore(DeliveryRepository deliveries, DeliveryProperties properties, Clock clock) {
    this.deliveries = deliveries;
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * Empty when there is nothing to send, for example because the same Kafka message arrived twice.
   *
   * @throws ClaimHeldException when another worker may still be sending it
   */
  @Transactional
  public Optional<Claim> claim(UUID deliveryId) {
    Current current = deliveries.findAndLock(deliveryId).orElse(null);
    if (current == null) {
      return Optional.empty();
    }
    Instant now = clock.instant();
    switch (current.status()) {
      case PENDING -> {}
      case IN_FLIGHT -> {
        if (current.claimedAt().isAfter(now.minus(properties.claimTimeout()))) {
          throw new ClaimHeldException(deliveryId);
        }
        var lost = new SendResult(null, "The worker stopped, so the result is unknown", null);
        deliveries.addAttempt(deliveryId, lost, current.claimedAt());
      }
      default -> {
        return Optional.empty();
      }
    }
    deliveries.markClaimed(deliveryId, now);
    return Optional.of(new Claim(deliveryId, current.eventId(), current.endpointId(), now));
  }

  @Transactional
  public void finish(Claim claim, SendResult result) {
    DeliveryStatus status =
        result.succeeded() ? DeliveryStatus.SUCCEEDED : DeliveryStatus.RETRY_SCHEDULED;
    if (finish(claim, status, result.statusCode(), result.error())) {
      deliveries.addAttempt(claim.deliveryId(), result, claim.claimedAt());
    }
  }

  /** Gives up without an attempt. */
  @Transactional
  public void abandon(Claim claim, String reason) {
    finish(claim, DeliveryStatus.DEAD, null, reason);
  }

  private boolean finish(Claim claim, DeliveryStatus status, Integer statusCode, String error) {
    boolean stillOurs = deliveries.finish(claim, status, statusCode, error, clock.instant());
    if (!stillOurs) {
      log.warn("Delivery {} took so long that another worker took over", claim.deliveryId());
    }
    return stillOurs;
  }
}
