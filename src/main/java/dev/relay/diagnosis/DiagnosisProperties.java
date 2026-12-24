package dev.relay.diagnosis;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param apiKey Google's key; without it, there are no diagnoses
 * @param baseUrl where to find Google's API; only set in tests
 * @param timeout for one answer
 * @param failuresInARow how many it takes to ask for a diagnosis
 * @param maxFailuresSent how many of the latest failures the AI gets to see
 * @param firstPause how long to wait after the first try without an answer; five times as long
 *     after each further one
 */
@ConfigurationProperties("relay.diagnosis")
record DiagnosisProperties(
    String apiKey,
    String model,
    String baseUrl,
    Duration timeout,
    int failuresInARow,
    int maxFailuresSent,
    int maxTries,
    Duration firstPause,
    Limits limits) {

  /** They keep one tenant from using up everything, and the bill small. */
  record Limits(Duration pausePerEndpoint, int perTenantPerDay, int totalPerDay) {}

  DiagnosisProperties {
    if (failuresInARow < 1 || maxFailuresSent < failuresInARow) {
      throw new IllegalArgumentException(
          "relay.diagnosis.failures-in-a-row must be at least 1 and at most max-failures-sent");
    }
    if (maxTries < 1) {
      throw new IllegalArgumentException("relay.diagnosis.max-tries must be at least 1");
    }
    if (!timeout.isPositive()) {
      throw new IllegalArgumentException("relay.diagnosis.timeout must be above 0");
    }
    // Otherwise a second instance could ask while the first is still waiting for the answer.
    if (firstPause.compareTo(timeout) <= 0) {
      throw new IllegalArgumentException(
          "relay.diagnosis.first-pause must be longer than relay.diagnosis.timeout");
    }
  }

  DiagnosisProperties with(Limits other) {
    return new DiagnosisProperties(
        apiKey,
        model,
        baseUrl,
        timeout,
        failuresInARow,
        maxFailuresSent,
        maxTries,
        firstPause,
        other);
  }

  @Override
  public String toString() {
    return "DiagnosisProperties[apiKey=***, model=" + model + ", limits=" + limits + "]";
  }
}
