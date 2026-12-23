package dev.relay.ingest;

import dev.relay.common.messaging.KafkaTopic;
import dev.relay.ingest.OutboxPublisher.BatchResult;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Empties the outbox, and says so once when publishing breaks and once when it recovers. */
@Component
class OutboxRelay {

  private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

  private final KafkaTopic topic;
  private final OutboxPublisher publisher;
  private volatile boolean failing;

  OutboxRelay(KafkaTopic eventsTopic, OutboxPublisher publisher) {
    this.topic = eventsTopic;
    this.publisher = publisher;
  }

  /** Publishes until nothing is left, or until Kafka can't be reached. */
  void drain() {
    Exception failure = null;
    Set<UUID> skippedTenants = new HashSet<>();
    try {
      topic.ensureExists();
      BatchResult result;
      do {
        result = publisher.publishBatch(skippedTenants);
        if (result.failure() != null) {
          failure = result.failure();
          skippedTenants.addAll(result.failedTenants());
          // Stops here if all of Kafka is down. Otherwise the other tenants still get their turn.
          topic.recheck();
        }
      } while (result.mayHaveMore() && !Thread.currentThread().isInterrupted());
    } catch (RuntimeException e) {
      failure = e;
    }
    report(failure);
  }

  private void report(Exception failure) {
    if (failure != null && !failing) {
      log.warn("Can't publish events; they stay in the outbox until this works again", failure);
    } else if (failure == null && failing) {
      log.info("Publishing events works again");
    }
    failing = failure != null;
  }
}
