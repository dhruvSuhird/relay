package dev.relay.ingest;

import dev.relay.common.messaging.Topics;
import dev.relay.ingest.OutboxRepository.OutboxRow;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Moves one batch from the outbox to Kafka.
 *
 * <p>A row is marked published only after Kafka confirms it. If the app dies in between, the row is
 * still unpublished and is sent again: at least once, never zero times.
 */
@Component
class OutboxPublisher {

  static final int BATCH_SIZE = 100;

  private final OutboxRepository outbox;
  private final KafkaTemplate<String, String> kafka;
  private final JsonMapper json;
  private final Clock clock;

  OutboxPublisher(
      OutboxRepository outbox, KafkaTemplate<String, String> kafka, JsonMapper json, Clock clock) {
    this.outbox = outbox;
    this.kafka = kafka;
    this.json = json;
    this.clock = clock;
  }

  /**
   * @param published how many events Kafka confirmed
   * @param failedTenants whose events are still waiting because a send failed
   * @param failure the last error, or null
   */
  record BatchResult(int published, Set<UUID> failedTenants, Exception failure) {

    boolean mayHaveMore() {
      return failure != null || published == BATCH_SIZE;
    }
  }

  /**
   * @param skippedTenants tenants to leave for later, so that their failing events don't hold up
   *     everyone else's
   */
  @Transactional
  public BatchResult publishBatch(Set<UUID> skippedTenants) {
    if (!outbox.tryLock()) {
      // Another instance is publishing. Two at once would mix up the order of events.
      return new BatchResult(0, Set.of(), null);
    }
    Exception failure = null;
    Set<UUID> failedTenants = new HashSet<>();
    List<PendingSend> sends = new ArrayList<>();
    for (OutboxRow row : outbox.findUnpublished(BATCH_SIZE, skippedTenants)) {
      try {
        sends.add(new PendingSend(row, send(row.message())));
      } catch (KafkaException e) {
        // With Kafka unreachable, each send blocks before failing, so don't try the others.
        failure = e;
        failedTenants.add(row.message().tenantId());
        break;
      }
    }
    List<Long> confirmed = new ArrayList<>();
    for (PendingSend send : sends) {
      try {
        // Always ends: the producer's delivery.timeout.ms fails sends that take too long.
        send.result().get();
        confirmed.add(send.row().id());
      } catch (ExecutionException e) {
        failure = e;
        failedTenants.add(send.row().message().tenantId());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        failure = e;
        break;
      }
    }
    outbox.markPublished(confirmed, clock.instant());
    return new BatchResult(confirmed.size(), failedTenants, failure);
  }

  /** The tenant ID is the key, so one tenant's events share a partition and stay in order. */
  private CompletableFuture<?> send(EventMessage message) {
    return kafka.send(
        Topics.EVENTS, message.tenantId().toString(), json.writeValueAsString(message));
  }

  private record PendingSend(OutboxRow row, CompletableFuture<?> result) {}
}
