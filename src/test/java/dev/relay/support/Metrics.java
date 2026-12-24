package dev.relay.support;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.boot.test.context.TestComponent;

/** Reads metrics. All tests share them, so compare the values from before and after. */
@TestComponent
public class Metrics {

  private final MeterRegistry registry;

  Metrics(MeterRegistry registry) {
    this.registry = registry;
  }

  /**
   * @param tags names and values in turn
   */
  public double count(String name, String... tags) {
    Counter counter = registry.find(name).tags(tags).counter();
    return counter == null ? 0 : counter.count();
  }

  public Timer timer(String name) {
    return registry.get(name).timer();
  }

  public double gauge(String name) {
    Gauge gauge = registry.get(name).gauge();
    return gauge.value();
  }
}
