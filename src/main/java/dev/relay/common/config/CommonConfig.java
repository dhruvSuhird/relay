package dev.relay.common.config;

import dev.relay.common.crypto.SecretCipher;
import java.time.Clock;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class CommonConfig {

  /** Ticks in microseconds, the precision Postgres stores, so saved times read back unchanged. */
  @Bean
  Clock clock() {
    return Clock.tick(Clock.systemUTC(), Duration.ofNanos(1_000));
  }

  @Bean
  SecretCipher secretCipher(RelayProperties properties) {
    return new SecretCipher(properties.encryptionKeyBytes());
  }
}
