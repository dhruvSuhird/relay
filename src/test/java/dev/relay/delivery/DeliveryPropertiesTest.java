package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.relay.delivery.DeliveryProperties.Retry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DeliveryPropertiesTest {

  @Test
  void acceptsASingleAttemptWithoutRetries() {
    assertThatCode(() -> new Retry(1, Duration.ofSeconds(1), 1, Duration.ofSeconds(1)))
        .doesNotThrowAnyException();
  }

  @ParameterizedTest
  @CsvSource({"0, 10, 3, 60", "10, 0, 3, 60", "10, -1, 3, 60", "10, 10, 0, 60", "10, 10, 3, 9"})
  void refusesRetrySettingsThatCannotWork(int attempts, long first, int multiplier, long max) {
    assertThatThrownBy(() ->
            new Retry(attempts, Duration.ofSeconds(first), multiplier, Duration.ofSeconds(max)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("relay.delivery.retry");
  }
}
