package dev.relay.ingest;

import dev.relay.ingest.OutboxPublisher.BatchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Empties the outbox, and says so once when publishing breaks and once when it recovers. */
@Component
class OutboxRelay {

  private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

  private final EventsTopic topic;
  private final OutboxPublisher publisher;
  private volatile boolean failing;

  OutboxRelay(EventsTopic topic, OutboxPublisher publisher) {
    this.topic = topic;
    this.publisher = publisher;
  }

  void drain() {
    try {
      topic.ensureExists();
      BatchResult result;
      do {
        result = publisher.publishBatch();
      } while (result.mayHaveMore());
      report(result.failure());
    } catch (RuntimeException e) {
      report(e);
    }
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
