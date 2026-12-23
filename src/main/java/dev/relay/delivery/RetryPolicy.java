package dev.relay.delivery;

import dev.relay.delivery.DeliveryProperties.Retry;
import java.time.Duration;
import java.util.Optional;
import java.util.function.DoubleSupplier;

/** Decides how long to wait before trying again, and when to give up. */
class RetryPolicy {

  private final Retry settings;
  private final DoubleSupplier random;

  /**
   * @param random gives values from 0 to 1
   */
  RetryPolicy(Retry settings, DoubleSupplier random) {
    this.settings = settings;
    this.random = random;
  }

  /**
   * Each pause is a multiple of the last one, up to a limit. A random part of up to half is taken
   * off, so deliveries that failed together don't all come back together.
   *
   * @param attempts how many have failed so far
   * @return empty when there are no attempts left
   */
  Optional<Duration> pauseAfter(int attempts) {
    if (attempts >= settings.maxAttempts()) {
      return Optional.empty();
    }
    Duration pause = settings.firstPause();
    for (int i = 1; i < attempts && pause.compareTo(settings.maxPause()) < 0; i++) {
      pause = pause.multipliedBy(settings.multiplier());
    }
    long longest = Math.min(pause.toMillis(), settings.maxPause().toMillis());
    return Optional.of(Duration.ofMillis(Math.round(longest * (1 + random.getAsDouble()) / 2)));
  }
}
