package dev.relay.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.delivery.FailureKind;
import dev.relay.delivery.RecentAttempts.Attempt;
import dev.relay.diagnosis.Evidence.Failure;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class EvidenceTest {

  private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

  /** A text could be anything, even a URL with a password. Numbers and fixed values can't. */
  @Test
  void hasNoRoomForText() {
    assertThat(Arrays.stream(Failure.class.getRecordComponents()).map(RecordComponent::getType))
        .allMatch(type -> type.isPrimitive() || type == Integer.class || type.isEnum());
  }

  @Test
  void onlyContainsFailuresSinceTheLastSuccess() {
    var evidence =
        Evidence.of(
            List.of(failed(503, 1), failed(500, 2), new Attempt(200, null, 5, NOW), failed(404, 9)),
            NOW);

    assertThat(evidence.failures())
        .containsExactly(
            new Failure(FailureKind.BAD_STATUS, 503, 40, 1),
            new Failure(FailureKind.BAD_STATUS, 500, 40, 2));
  }

  @Test
  void showsHowOftenEachFailureHappened() {
    var evidence = Evidence.of(List.of(failed(503, 1), failed(500, 2), failed(503, 3)), NOW);

    assertThat(evidence.counts())
        .containsExactly(
            new Evidence.Count(FailureKind.BAD_STATUS, 503, 2),
            new Evidence.Count(FailureKind.BAD_STATUS, 500, 1));
  }

  @ParameterizedTest
  @EnumSource(FailureKind.class)
  void thePromptHasWordsForEveryKind(FailureKind kind) {
    Integer status = kind == FailureKind.BAD_STATUS ? 418 : null;

    String prompt = Prompt.about(new Evidence(List.of(new Failure(kind, status, 40, 75))));

    assertThat(prompt).contains("75 s ago", "40 ms").doesNotContain("null", kind.name());
  }

  private static Attempt failed(int status, int secondsAgo) {
    return new Attempt(status, FailureKind.BAD_STATUS, 40, NOW.minusSeconds(secondsAgo));
  }
}
