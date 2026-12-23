package dev.relay.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.relay.common.config.RelayProperties.Endpoints;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class RelayPropertiesTest {

  private static final Endpoints ENDPOINTS = new Endpoints(false, Duration.ofHours(24));
  private static final String ADMIN_KEY = "admin-key-that-is-at-least-32-characters";
  // 32 zero bytes and 16 zero bytes.
  private static final String KEY_256_BIT = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
  private static final String JWT_KEY = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=";
  private static final String KEY_128_BIT = "AAAAAAAAAAAAAAAAAAAAAA==";

  @Test
  void decodesTheEncryptionKey() {
    var properties = new RelayProperties(ADMIN_KEY, KEY_256_BIT, JWT_KEY, ENDPOINTS);

    assertThat(properties.encryptionKeyBytes()).isEqualTo(new byte[32]);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "too-short"})
  void refusesAMissingOrShortAdminKey(String adminKey) {
    assertThatThrownBy(() -> new RelayProperties(adminKey, KEY_256_BIT, JWT_KEY, ENDPOINTS))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("RELAY_ADMIN_KEY");
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "not base64!", KEY_128_BIT})
  void refusesAMissingOrWrongSizeEncryptionKey(String encryptionKey) {
    assertThatThrownBy(() -> new RelayProperties(ADMIN_KEY, encryptionKey, JWT_KEY, ENDPOINTS))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("RELAY_ENCRYPTION_KEY");
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "not base64!", KEY_128_BIT})
  void refusesAMissingOrWrongSizeJwtKey(String jwtKey) {
    assertThatThrownBy(() -> new RelayProperties(ADMIN_KEY, KEY_256_BIT, jwtKey, ENDPOINTS))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("RELAY_JWT_KEY");
  }

  /** Whoever learns one key must not get the other one with it. */
  @Test
  void refusesTheSameKeyForBothPurposes() {
    assertThatThrownBy(() -> new RelayProperties(ADMIN_KEY, KEY_256_BIT, KEY_256_BIT, ENDPOINTS))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("different");
  }

  @Test
  void neverPrintsTheKeys() {
    var properties = new RelayProperties(ADMIN_KEY, KEY_256_BIT, JWT_KEY, ENDPOINTS);

    assertThat(properties.toString()).doesNotContain(ADMIN_KEY, KEY_256_BIT, JWT_KEY);
  }
}
