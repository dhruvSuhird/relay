package dev.relay.delivery;

import dev.relay.common.messaging.BatchResult;
import dev.relay.common.messaging.BatchSender;
import dev.relay.common.messaging.Topics;
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves one batch of due retries or dead letters to Kafka.
 *
 * <p>The rows stay locked until Kafka has confirmed them, and other instances skip locked rows, so
 * two instances never take the same one. A row is updated only after its message is confirmed. If
 * the app dies in between, the row is sent again.
 */
@Component
class RetryPublisher {

  private final DeliveryRepository deliveries;
  private final BatchSender sender;
  private final Clock clock;

  RetryPublisher(DeliveryRepository deliveries, BatchSender sender, Clock clock) {
    this.deliveries = deliveries;
    this.sender = sender;
    this.clock = clock;
  }

  /**
   * @param skippedEndpoints endpoints to leave for later, because Kafka refused their messages
   * @param skippedTenants tenants to leave for later, because they have had their share
   */
  @Transactional
  public BatchResult<DeliveryMessage> queueDueRetries(
      Set<UUID> skippedEndpoints, Set<UUID> skippedTenants) {
    BatchResult<DeliveryMessage> result =
        sender.send(
            Topics.DELIVERIES,
            deliveries.lockDueRetries(
                clock.instant(), BatchSender.BATCH_SIZE, skippedEndpoints, skippedTenants),
            DeliveryMessage::endpointId,
            message -> message);
    // A worker that gets the message before this commits waits for the lock, then sees PENDING.
    deliveries.markPending(
        result.confirmed().stream().map(DeliveryMessage::deliveryId).toList(), clock.instant());
    return result;
  }

  /**
   * @param skippedEndpoints endpoints to leave for later, because Kafka refused their messages
   */
  @Transactional
  public BatchResult<DeadLetter> sendDeadLetters(Set<UUID> skippedEndpoints) {
    BatchResult<DeadLetter> result =
        sender.send(
            Topics.DEAD_LETTER,
            deliveries.lockUnsentDeadLetters(BatchSender.BATCH_SIZE, skippedEndpoints),
            DeadLetter::endpointId,
            letter -> letter);
    deliveries.markDeadLettersSent(
        result.confirmed().stream().map(DeadLetter::deliveryId).toList(), clock.instant());
    return result;
  }
}
