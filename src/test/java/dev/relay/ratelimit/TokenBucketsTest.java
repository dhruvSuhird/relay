package dev.relay.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.relay.ratelimit.RateLimitProperties.Limit;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

@ExtendWith(OutputCaptureExtension.class)
class TokenBucketsTest {

  /** The app must also start, and accept events, when Redis has never been there. */
  @Test
  void allowsEverythingWhenRedisCannotBeReached() {
    var connections =
        new LettuceConnectionFactory(
            new RedisStandaloneConfiguration("localhost", 1),
            LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(100)).build());
    connections.afterPropertiesSet();
    connections.start();
    try {
      var limiter =
          new RateLimiter(
              new TokenBuckets(connections),
              new RateLimitProperties(new Limit(1, 1), new Limit(1, 1)));
      UUID tenant = UUID.randomUUID();

      for (int i = 0; i < 5; i++) {
        assertThat(limiter.allowDelivery(tenant)).isTrue();
        assertThat(limiter.waitBeforeRequest(tenant)).isEmpty();
      }
    } finally {
      connections.destroy();
    }
  }

  /** During an outage every request asks again, so a warning for each would fill the log. */
  @Test
  void warnsOncePerOutageAndLeavesRedisAloneInBetween(CapturedOutput output) throws Exception {
    LettuceConnectionFactory connections = mock();
    when(connections.getRequiredNativeClient()).thenThrow(new IllegalStateException("No Redis"));
    var limiter =
        new RateLimiter(
            new TokenBuckets(connections),
            new RateLimitProperties(new Limit(1, 1), new Limit(1, 1)));
    UUID tenant = UUID.randomUUID();

    for (int i = 0; i < 5; i++) {
      assertThat(limiter.allowDelivery(tenant)).isTrue();
    }
    verify(connections, times(1)).getRequiredNativeClient();

    Thread.sleep(1100);
    assertThat(limiter.allowDelivery(tenant)).isTrue();

    verify(connections, times(2)).getRequiredNativeClient();
    assertThat(output.getAll()).containsOnlyOnce("Can't reach Redis");
  }

  @ParameterizedTest
  @CsvSource({"0, 10", "10, 0", "-1, 10"})
  void refusesLimitsThatWouldBlockEverything(int perSecond, int burst) {
    assertThatThrownBy(() -> new Limit(perSecond, burst))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("relay.rate-limit");
  }
}
