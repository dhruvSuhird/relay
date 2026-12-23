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
  private final RetryPolicy retries;
  private final Clock clock;

  DeliveryStore(
      DeliveryRepository deliveries,
      DeliveryProperties properties,
      RetryPolicy retries,
      Clock clock) {
    this.deliveries = deliveries;
    this.properties = properties;
    this.retries = retries;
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
        if (retries.pauseAfter(current.attemptsThisRound() + 1).isEmpty()) {
          deliveries.release(deliveryId, DeliveryStatus.DEAD, lost, null, now);
          return Optional.empty();
        }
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
    Current current = lockIfStillClaimed(claim).orElse(null);
    if (current == null) {
      return;
    }
    deliveries.addAttempt(claim.deliveryId(), result, claim.claimedAt());
    Instant now = clock.instant();
    if (result.succeeded()) {
      deliveries.release(claim.deliveryId(), DeliveryStatus.SUCCEEDED, result, null, now);
      return;
    }
    Instant nextRetry =
        retries.pauseAfter(current.attemptsThisRound() + 1).map(now::plus).orElse(null);
    DeliveryStatus status =
        nextRetry == null ? DeliveryStatus.DEAD : DeliveryStatus.RETRY_SCHEDULED;
    deliveries.release(claim.deliveryId(), status, result, nextRetry, now);
  }

  /** Gives up without an attempt. */
  @Transactional
  public void abandon(Claim claim, String reason) {
    if (lockIfStillClaimed(claim).isPresent()) {
      var result = new SendResult(null, reason, null);
      deliveries.release(claim.deliveryId(), DeliveryStatus.DEAD, result, null, clock.instant());
    }
  }

  /** Empty if the claim has expired and another worker took over. */
  private Optional<Current> lockIfStillClaimed(Claim claim) {
    Optional<Current> current =
        deliveries
            .findAndLock(claim.deliveryId())
            .filter(c -> claim.claimedAt().equals(c.claimedAt()));
    if (current.isEmpty()) {
      log.warn("Delivery {} took so long that another worker took over", claim.deliveryId());
    }
    return current;
  }
}
