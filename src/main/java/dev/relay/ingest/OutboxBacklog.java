package dev.relay.ingest;

import dev.relay.ingest.OutboxRepository.Waiting;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Shows how many events Kafka hasn't got yet, and the age of the oldest. A growing age means that
 * events are stuck, whatever the reason.
 *
 * <p>Measured now and then instead of whenever someone reads the metrics. Otherwise a busy database
 * would hold up all other metrics just when they are needed. All instances show the same numbers.
 */
@Component
class OutboxBacklog {

  private static final Waiting UNKNOWN = new Waiting(Double.NaN, Double.NaN);

  private final OutboxRepository outbox;
  private volatile Waiting waiting = UNKNOWN;

  OutboxBacklog(OutboxRepository outbox, MeterRegistry metrics) {
    this.outbox = outbox;
    Gauge.builder("relay.outbox.waiting", () -> waiting.events()).register(metrics);
    Gauge.builder("relay.outbox.oldest.age", () -> waiting.oldestSeconds())
        .baseUnit("seconds")
        .register(metrics);
  }

  void measure() {
    // Unknown until the answer is there. An old number would look as if all was well.
    Waiting measured = UNKNOWN;
    try {
      measured = outbox.countWaiting();
    } finally {
      waiting = measured;
    }
  }
}
