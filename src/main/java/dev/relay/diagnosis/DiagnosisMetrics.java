package dev.relay.diagnosis;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** Exists without a key too, so that the dashboard shows zero instead of nothing. */
@Component
class DiagnosisMetrics {

  private static final Duration[] ANSWER_TIMES = {
    Duration.ofMillis(500),
    Duration.ofSeconds(1),
    Duration.ofSeconds(2),
    Duration.ofSeconds(5),
    Duration.ofSeconds(10),
    Duration.ofSeconds(30)
  };

  private final Counter done;
  private final Counter failed;
  private final Counter refused;
  private final Timer time;

  DiagnosisMetrics(MeterRegistry metrics) {
    this.done = metrics.counter("relay.diagnoses", "result", "done");
    this.failed = metrics.counter("relay.diagnoses", "result", "failed");
    this.refused = metrics.counter("relay.diagnoses", "result", "refused");
    this.time =
        Timer.builder("relay.diagnosis.time")
            .serviceLevelObjectives(ANSWER_TIMES)
            .register(metrics);
  }

  void done() {
    done.increment();
  }

  void failed() {
    failed.increment();
  }

  void refused() {
    refused.increment();
  }

  /** How long Google takes, whatever the result. */
  Timer time() {
    return time;
  }
}
