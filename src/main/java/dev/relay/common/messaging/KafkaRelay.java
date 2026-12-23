package dev.relay.common.messaging;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Moves waiting rows from Postgres to a topic, and says so once when that breaks and once when it
 * recovers.
 */
public class KafkaRelay {

  private static final Logger log = LoggerFactory.getLogger(KafkaRelay.class);

  private final String what;
  private final KafkaTopic topic;
  private final Function<Set<UUID>, BatchResult<?>> sendBatch;
  private volatile boolean failing;

  /**
   * @param what the kind of rows, for the log
   * @param sendBatch sends the next rows, except those with the given keys
   */
  public KafkaRelay(String what, KafkaTopic topic, Function<Set<UUID>, BatchResult<?>> sendBatch) {
    this.what = what;
    this.topic = topic;
    this.sendBatch = sendBatch;
  }

  /** Sends until nothing is left, or until Kafka can't be reached. */
  public void drain() {
    Exception failure = null;
    Set<UUID> skippedKeys = new HashSet<>();
    try {
      topic.ensureExists();
      BatchResult<?> result;
      do {
        result = sendBatch.apply(skippedKeys);
        if (result.failure() != null) {
          failure = result.failure();
          skippedKeys.addAll(result.failedKeys());
          // Stops here if all of Kafka is down. Otherwise the other keys still get their turn.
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
      log.warn("Can't send {} to Kafka; they wait in Postgres until this works", what, failure);
    } else if (failure == null && failing) {
      log.info("Sending {} to Kafka works again", what);
    }
    failing = failure != null;
  }
}
