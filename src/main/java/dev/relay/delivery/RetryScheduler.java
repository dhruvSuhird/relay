package dev.relay.delivery;

import dev.relay.common.logging.LogContext;
import dev.relay.common.messaging.BatchResult;
import dev.relay.common.messaging.BatchSender;
import dev.relay.common.messaging.KafkaRelay;
import dev.relay.common.messaging.KafkaTopic;
import dev.relay.delivery.DeliveryMetrics.Outcome;
import dev.relay.delivery.DeliveryRepository.LostClaim;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Queues deliveries again when their time has come, finds lost ones and reports the dead ones. */
@Component
class RetryScheduler {

  private static final Logger log = LoggerFactory.getLogger(RetryScheduler.class);

  /**
   * How many deliveries a tenant gets per run. More would only be put back again and again if the
   * tenant can't send that fast. The rest is safe in Postgres and costs nothing there.
   */
  private static final int SHARE_PER_TENANT = 100;

  private final KafkaRelay retries;
  private final KafkaRelay deadLetters;
  private final RetryPublisher publisher;
  private final DeliveryStore deliveries;
  private final DeliveryMetrics metrics;
  private volatile boolean recoveryFailing;

  RetryScheduler(
      KafkaTopic deliveriesTopic,
      KafkaTopic deadLetterTopic,
      RetryPublisher publisher,
      DeliveryStore deliveries,
      DeliveryMetrics metrics) {
    this.retries = new KafkaRelay("retries", deliveriesTopic);
    this.deadLetters = new KafkaRelay("dead letters", deadLetterTopic);
    this.publisher = publisher;
    this.deliveries = deliveries;
    this.metrics = metrics;
  }

  void queueDueRetries() {
    Map<UUID, Integer> queued = new HashMap<>();
    Set<UUID> doneTenants = new HashSet<>();
    retries.drain(skippedEndpoints -> {
      BatchResult<DeliveryMessage> batch = publisher.queueDueRetries(skippedEndpoints, doneTenants);
      for (DeliveryMessage message : batch.confirmed()) {
        if (queued.merge(message.tenantId(), 1, Integer::sum) >= SHARE_PER_TENANT) {
          doneTenants.add(message.tenantId());
        }
      }
      return batch;
    });
  }

  void sendDeadLetters() {
    deadLetters.drain(skippedEndpoints -> {
      BatchResult<DeadLetter> batch = publisher.sendDeadLetters(skippedEndpoints);
      metrics.dead(batch.confirmed().size());
      return batch;
    });
  }

  /** Kafka no longer has their messages, so nothing else would send these again. */
  void recoverLostDeliveries() {
    try {
      List<LostClaim> found;
      do {
        found = deliveries.recoverLost(BatchSender.BATCH_SIZE);
        found.forEach(this::report);
      } while (found.size() == BatchSender.BATCH_SIZE);
      recoveryFailing = false;
    } catch (RuntimeException e) {
      // Runs every second, so say it only once per outage.
      if (!recoveryFailing) {
        log.warn("Can't look for lost deliveries; trying again until this works", e);
      }
      recoveryFailing = true;
    }
  }

  private void report(LostClaim lost) {
    metrics.attempt(Outcome.LOST);
    try (var ids =
        LogContext.open()
            .tenant(lost.tenantId())
            .event(lost.eventId())
            .endpoint(lost.endpointId())
            .delivery(lost.deliveryId())) {
      log.warn("An attempt was lost because its worker stopped");
    }
  }
}
