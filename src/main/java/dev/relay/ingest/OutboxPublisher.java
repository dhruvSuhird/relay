package dev.relay.ingest;

import dev.relay.common.messaging.BatchResult;
import dev.relay.common.messaging.BatchSender;
import dev.relay.common.messaging.Topics;
import dev.relay.ingest.OutboxRepository.OutboxRow;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves one batch from the outbox to Kafka.
 *
 * <p>A row is marked published only after Kafka confirms it. If the app dies in between, the row is
 * still unpublished and is sent again: at least once, never zero times.
 */
@Component
class OutboxPublisher {

  private final OutboxRepository outbox;
  private final BatchSender sender;
  private final Clock clock;

  OutboxPublisher(OutboxRepository outbox, BatchSender sender, Clock clock) {
    this.outbox = outbox;
    this.sender = sender;
    this.clock = clock;
  }

  /**
   * @param skippedTenants tenants to leave for later, so that their failing events don't hold up
   *     everyone else's
   */
  @Transactional
  public BatchResult<OutboxRow> publishBatch(Set<UUID> skippedTenants) {
    if (!outbox.tryLock()) {
      // Another instance is publishing. Two at once would mix up the order of events.
      return new BatchResult<>(List.of(), Set.of(), null);
    }
    // The tenant ID is the key, so one tenant's events share a partition and stay in order.
    BatchResult<OutboxRow> result =
        sender.send(
            Topics.EVENTS,
            outbox.findUnpublished(BatchSender.BATCH_SIZE, skippedTenants),
            row -> row.message().tenantId(),
            OutboxRow::message);
    outbox.markPublished(result.confirmed().stream().map(OutboxRow::id).toList(), clock.instant());
    return result;
  }
}
