package dev.relay.delivery;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.stereotype.Component;

/**
 * Shows how many deliveries should have been queued again by now. Measured now and then, so that a
 * busy database can't hold up the other metrics. All instances show the same number.
 */
@Component
class RetryBacklog {

  private final DeliveryRepository deliveries;
  private final Clock clock;
  private volatile double due = Double.NaN;

  RetryBacklog(DeliveryRepository deliveries, Clock clock, MeterRegistry metrics) {
    this.deliveries = deliveries;
    this.clock = clock;
    Gauge.builder("relay.retries.due", () -> due).register(metrics);
  }

  void measure() {
    // Unknown if this fails. An old number would look as if all was well.
    double measured = Double.NaN;
    try {
      measured = deliveries.countDueRetries(clock.instant());
    } finally {
      due = measured;
    }
  }
}
