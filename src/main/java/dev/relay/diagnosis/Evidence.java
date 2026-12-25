package dev.relay.diagnosis;

import dev.relay.delivery.FailureKind;
import dev.relay.delivery.RecentAttempts.Attempt;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything that Google gets to know about an endpoint. There is no text in here on purpose: a
 * text could contain something private, or instructions for the AI.
 *
 * @param failures in a row, the newest first
 */
record Evidence(List<Failure> failures) {

  /**
   * @param statusCode null if the endpoint didn't answer
   */
  record Failure(FailureKind kind, Integer statusCode, long responseMs, long secondsAgo) {}

  /** How often the same thing happened. */
  record Count(FailureKind failure, Integer statusCode, int count) {}

  private record Sort(FailureKind kind, Integer statusCode) {}

  /**
   * @param newestFirst only those since the last success count
   */
  static Evidence of(List<Attempt> newestFirst, Instant now) {
    return new Evidence(
        newestFirst.stream()
            .takeWhile(attempt -> attempt.failure() != null)
            .map(attempt ->
                new Failure(
                    attempt.failure(),
                    attempt.statusCode(),
                    attempt.responseMs(),
                    Math.max(0, Duration.between(attempt.at(), now).toSeconds())))
            .toList());
  }

  List<Count> counts() {
    Map<Sort, Integer> counts = new LinkedHashMap<>();
    for (Failure failure : failures) {
      counts.merge(new Sort(failure.kind(), failure.statusCode()), 1, Integer::sum);
    }
    return counts.entrySet().stream()
        .map(sort -> new Count(sort.getKey().kind(), sort.getKey().statusCode(), sort.getValue()))
        .toList();
  }

  /** Whether the latest failures are of a sort that is already in the other evidence. */
  boolean addsNothingTo(Evidence other, int latest) {
    List<Sort> known = other.sorts();
    return known.containsAll(new Evidence(failures.stream().limit(latest).toList()).sorts());
  }

  private List<Sort> sorts() {
    return failures.stream().map(f -> new Sort(f.kind(), f.statusCode())).distinct().toList();
  }
}
