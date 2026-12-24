package dev.relay.delivery;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * What the dashboard knows about deliveries. There are no tenant or endpoint IDs in here: each one
 * would add another set of numbers, without a limit. The logs have them.
 */
@Component
class DeliveryMetrics {

  enum Outcome {
    SUCCEEDED,
    FAILED,
    /** Not sent, because the endpoint keeps failing. */
    SKIPPED,
    /** The instance stopped before the result was saved. */
    LOST
  }

  /** Why a delivery was put back for a moment without using up an attempt. */
  enum Reason {
    RATE,
    SLOTS,
    BREAKER_TEST
  }

  private static final Duration[] RESPONSE_TIMES = {
    Duration.ofMillis(10), Duration.ofMillis(25), Duration.ofMillis(50), Duration.ofMillis(100),
    Duration.ofMillis(250), Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(3),
    Duration.ofSeconds(10)
  };

  /** Up to an hour, because the time of a delivery includes its retries. */
  private static final Duration[] DELIVERY_TIMES = {
    Duration.ofMillis(25), Duration.ofMillis(50), Duration.ofMillis(100), Duration.ofMillis(250),
    Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofMillis(2500), Duration.ofSeconds(5),
    Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(5),
    Duration.ofMinutes(15), Duration.ofHours(1)
  };

  private final Map<Outcome, Counter> attempts = new EnumMap<>(Outcome.class);
  private final Map<Reason, Counter> postponed = new EnumMap<>(Reason.class);
  private final Counter dead;
  private final Timer responseTime;
  private final Timer deliveryTime;

  DeliveryMetrics(MeterRegistry metrics) {
    for (Outcome outcome : Outcome.values()) {
      attempts.put(
          outcome, metrics.counter("relay.delivery.attempts", "outcome", lowerCase(outcome)));
    }
    for (Reason reason : Reason.values()) {
      postponed.put(
          reason, metrics.counter("relay.deliveries.postponed", "reason", lowerCase(reason)));
    }
    this.dead = metrics.counter("relay.deliveries.dead");
    this.responseTime =
        Timer.builder("relay.subscriber.response")
            .serviceLevelObjectives(RESPONSE_TIMES)
            .register(metrics);
    this.deliveryTime =
        Timer.builder("relay.delivery.time")
            .serviceLevelObjectives(DELIVERY_TIMES)
            .register(metrics);
  }

  void attempt(Outcome outcome) {
    attempts.get(outcome).increment();
  }

  void postponed(Reason reason) {
    postponed.get(reason).increment();
  }

  void dead(int count) {
    dead.increment(count);
  }

  void responseTook(Duration time) {
    responseTime.record(time);
  }

  /**
   * @param time since the event was accepted
   */
  void deliveredAfter(Duration time) {
    deliveryTime.record(time);
  }

  private static String lowerCase(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }
}
