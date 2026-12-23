package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.relay.delivery.DeliveryProperties.Concurrency;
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

  /** Otherwise a second instance could take a delivery that the first is still sending. */
  @Test
  void refusesAClaimTimeoutThatIsTooShort() {
    assertThatCode(() -> withClaimTimeout(Duration.ofSeconds(20))).doesNotThrowAnyException();
    assertThatThrownBy(() -> withClaimTimeout(Duration.ofSeconds(19)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("relay.delivery.claim-timeout");
  }

  private static DeliveryProperties withClaimTimeout(Duration claimTimeout) {
    return new DeliveryProperties(
        Duration.ofSeconds(3), Duration.ofSeconds(10), claimTimeout, false, null, null, null);
  }

  @ParameterizedTest
  @CsvSource({"0, 10", "11, 10"})
  void refusesSlotsThatCannotWork(int perTenant, int total) {
    assertThatThrownBy(() -> new Concurrency(perTenant, total))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("relay.delivery.concurrency");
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
