package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.delivery.DeliveryProperties.Retry;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RetryPolicyTest {

  private static final Retry SETTINGS =
      new Retry(10, Duration.ofSeconds(10), 3, Duration.ofHours(6));

  @ParameterizedTest
  @CsvSource({
    "1, 10",
    "2, 30",
    "3, 90",
    "4, 270",
    "5, 810",
    "6, 2430",
    "7, 7290",
    "8, 21600",
    "9, 21600"
  })
  void eachPauseIsThreeTimesTheLastUpToSixHours(int attempts, long seconds) {
    assertThat(new RetryPolicy(SETTINGS, () -> 1.0).pauseAfter(attempts))
        .contains(Duration.ofSeconds(seconds));
  }

  @ParameterizedTest
  @CsvSource({"0.0, 135", "0.5, 202.5", "0.9, 256.5"})
  void aRandomPartOfUpToHalfIsTakenOff(double random, double seconds) {
    assertThat(new RetryPolicy(SETTINGS, () -> random).pauseAfter(4))
        .contains(Duration.ofMillis((long) (seconds * 1000)));
  }

  @Test
  void thereIsNoRetryAfterTheLastAttempt() {
    var policy = new RetryPolicy(SETTINGS, () -> 0.5);

    assertThat(policy.pauseAfter(10)).isEqualTo(Optional.empty());
    assertThat(policy.pauseAfter(11)).isEqualTo(Optional.empty());
  }

  /** Multiplying first and applying the limit afterwards would overflow. */
  @Test
  void manyAttemptsDoNotOverflow() {
    var settings = new Retry(1000, Duration.ofSeconds(10), 3, Duration.ofHours(6));

    assertThat(new RetryPolicy(settings, () -> 1.0).pauseAfter(999)).contains(Duration.ofHours(6));
  }
}
