package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.delivery.DeliveryProperties.Breaker;
import dev.relay.delivery.EndpointBreakers.Answer;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EndpointBreakersTest {

  private static final UUID ENDPOINT = UUID.randomUUID();
  private static final Duration OPEN_FOR = Duration.ofMillis(300);

  private final EndpointBreakers breakers = new EndpointBreakers(new Breaker(80, 10, 5, OPEN_FOR));

  @Test
  void opensAfterFiveFailures() {
    fail(4);
    assertThat(breakers.ask(ENDPOINT)).isEqualTo(Answer.SEND);

    assertThat(breakers.record(ENDPOINT, false)).as("open").isTrue();

    assertThat(breakers.ask(ENDPOINT)).isEqualTo(Answer.SKIP);
    assertThat(breakers.ask(UUID.randomUUID())).as("another endpoint").isEqualTo(Answer.SEND);
  }

  @Test
  void staysClosedForAnEndpointThatOnlySometimesFails() {
    for (int i = 0; i < 20; i++) {
      assertThat(breakers.ask(ENDPOINT)).isEqualTo(Answer.SEND);
      breakers.record(ENDPOINT, i % 2 == 0);
    }
  }

  @Test
  void letsOneTestThroughAndClosesWhenItSucceeds() throws Exception {
    fail(5);
    Thread.sleep(OPEN_FOR.plusMillis(50));

    assertThat(breakers.ask(ENDPOINT)).isEqualTo(Answer.SEND);
    assertThat(breakers.ask(ENDPOINT)).isEqualTo(Answer.WAIT);
    breakers.record(ENDPOINT, true);

    assertThat(breakers.ask(ENDPOINT)).isEqualTo(Answer.SEND);
    assertThat(breakers.ask(ENDPOINT)).isEqualTo(Answer.SEND);
  }

  @Test
  void opensAgainWhenTheTestFails() throws Exception {
    fail(5);
    Thread.sleep(OPEN_FOR.plusMillis(50));
    breakers.ask(ENDPOINT);

    assertThat(breakers.record(ENDPOINT, false)).as("open").isTrue();

    assertThat(breakers.ask(ENDPOINT)).isEqualTo(Answer.SKIP);
  }

  /** The test may be cancelled, for example by the rate limit. The next one must get the chance. */
  @Test
  void aTestThatWasNeverSentIsHandedOn() throws Exception {
    fail(5);
    Thread.sleep(OPEN_FOR.plusMillis(50));
    breakers.ask(ENDPOINT);

    breakers.cancel(ENDPOINT);

    assertThat(breakers.ask(ENDPOINT)).isEqualTo(Answer.SEND);
  }

  private void fail(int times) {
    for (int i = 0; i < times; i++) {
      breakers.ask(ENDPOINT);
      breakers.record(ENDPOINT, false);
    }
  }
}
