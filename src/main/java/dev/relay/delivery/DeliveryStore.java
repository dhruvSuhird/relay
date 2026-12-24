package dev.relay.delivery;

import dev.relay.delivery.DeliveryRepository.Current;
import dev.relay.delivery.DeliveryRepository.LostClaim;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
  private static final Duration POSTPONED_BY = Duration.ofSeconds(1);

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
   */
  @Transactional
  public Optional<Claim> claim(UUID deliveryId) {
    Current current = lockIfPending(deliveryId).orElse(null);
    if (current == null) {
      return Optional.empty();
    }
    Instant now = clock.instant();
    deliveries.markClaimed(deliveryId, now);
    return Optional.of(
        new Claim(deliveryId, current.eventId(), current.endpointId(), now, current.replayed()));
  }

  /** Puts a delivery back for a moment, without using up an attempt. */
  @Transactional
  public void postpone(UUID deliveryId) {
    if (lockIfPending(deliveryId).isPresent()) {
      Instant now = clock.instant();
      deliveries.postpone(deliveryId, now.plus(POSTPONED_BY), now);
    }
  }

  /**
   * Locking comes first on purpose. The retry scheduler sends the message to Kafka shortly before
   * it saves PENDING, so a statement that looks for PENDING without waiting could miss the row.
   */
  private Optional<Current> lockIfPending(UUID deliveryId) {
    return deliveries.findAndLock(deliveryId).filter(c -> c.status() == DeliveryStatus.PENDING);
  }

  /** An attempt that was saved, and what became of the delivery. */
  record SavedAttempt(int number, DeliveryStatus status) {}

  /** Empty if the result came too late, so that nothing was saved. */
  @Transactional
  public Optional<SavedAttempt> finish(Claim claim, SendResult result) {
    Current current = lockIfStillClaimed(claim).orElse(null);
    if (current == null) {
      return Optional.empty();
    }
    if (result.succeeded()) {
      int number = deliveries.addAttempt(claim.deliveryId(), result, claim.claimedAt());
      deliveries.release(
          claim.deliveryId(), DeliveryStatus.SUCCEEDED, result, null, clock.instant());
      return Optional.of(new SavedAttempt(number, DeliveryStatus.SUCCEEDED));
    }
    return Optional.of(
        fail(claim.deliveryId(), current.attemptsThisRound(), result, claim.claimedAt()));
  }

  /** Uses up an attempt without sending anything. */
  @Transactional
  public Optional<SavedAttempt> skip(UUID deliveryId, String reason) {
    return lockIfPending(deliveryId)
        .map(current ->
            fail(
                deliveryId,
                current.attemptsThisRound(),
                new SendResult(null, reason, null),
                clock.instant()));
  }

  private SavedAttempt fail(
      UUID deliveryId, int attemptsBefore, SendResult result, Instant attemptedAt) {
    int number = deliveries.addAttempt(deliveryId, result, attemptedAt);
    Instant now = clock.instant();
    Instant nextRetry = retries.pauseAfter(attemptsBefore + 1).map(now::plus).orElse(null);
    DeliveryStatus status =
        nextRetry == null ? DeliveryStatus.DEAD : DeliveryStatus.RETRY_SCHEDULED;
    deliveries.release(deliveryId, status, result, nextRetry, now);
    return new SavedAttempt(number, status);
  }

  /** Gives up without an attempt. */
  @Transactional
  public void abandon(Claim claim, String reason) {
    if (lockIfStillClaimed(claim).isPresent()) {
      var result = new SendResult(null, reason, null);
      deliveries.release(claim.deliveryId(), DeliveryStatus.DEAD, result, null, clock.instant());
    }
  }

  /**
   * Records an unknown result for deliveries whose worker died, and makes them due again.
   *
   * @return what was found
   */
  @Transactional
  public List<LostClaim> recoverLost(int limit) {
    Instant now = clock.instant();
    List<LostClaim> claims =
        deliveries.lockExpiredClaims(now.minus(properties.claimTimeout()), limit);
    var unknown = new SendResult(null, "The worker stopped, so the result is unknown", null);
    for (LostClaim claim : claims) {
      deliveries.addAttempt(claim.deliveryId(), unknown, claim.claimedAt());
      // Without another pause, because this wasn't the endpoint's fault.
      if (retries.pauseAfter(claim.attemptsThisRound() + 1).isPresent()) {
        deliveries.release(claim.deliveryId(), DeliveryStatus.RETRY_SCHEDULED, unknown, now, now);
      } else {
        deliveries.release(claim.deliveryId(), DeliveryStatus.DEAD, unknown, null, now);
      }
    }
    return claims;
  }

  /** Empty if the claim has expired and {@link #recoverLost} has ended it. */
  private Optional<Current> lockIfStillClaimed(Claim claim) {
    Optional<Current> current =
        deliveries
            .findAndLock(claim.deliveryId())
            .filter(c -> claim.claimedAt().equals(c.claimedAt()));
    if (current.isEmpty()) {
      log.warn("Delivery {} took so long that it was given up as lost", claim.deliveryId());
    }
    return current;
  }
}
