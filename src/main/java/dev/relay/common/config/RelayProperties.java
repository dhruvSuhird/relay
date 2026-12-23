package dev.relay.common.config;

import java.time.Duration;
import java.util.Base64;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Relay's own settings. Checked by hand rather than with validation annotations, because Spring
 * prints the rejected value when an annotation fails, and these values are secrets.
 */
@ConfigurationProperties("relay")
public record RelayProperties(
    String adminKey, String encryptionKey, String jwtKey, @DefaultValue Endpoints endpoints) {

  private static final int MIN_ADMIN_KEY_LENGTH = 32;
  private static final int KEY_BYTES = 32;

  public RelayProperties {
    if (adminKey == null || adminKey.length() < MIN_ADMIN_KEY_LENGTH) {
      throw new IllegalArgumentException(
          "RELAY_ADMIN_KEY must be set to at least " + MIN_ADMIN_KEY_LENGTH + " characters");
    }
    requireKey("RELAY_ENCRYPTION_KEY", encryptionKey);
    requireKey("RELAY_JWT_KEY", jwtKey);
    if (jwtKey.equals(encryptionKey)) {
      throw new IllegalArgumentException(
          "RELAY_JWT_KEY and RELAY_ENCRYPTION_KEY must be different keys");
    }
  }

  public byte[] encryptionKeyBytes() {
    return Base64.getDecoder().decode(encryptionKey);
  }

  public byte[] jwtKeyBytes() {
    return Base64.getDecoder().decode(jwtKey);
  }

  @Override
  public String toString() {
    return "RelayProperties[adminKey=***, encryptionKey=***, jwtKey=***, endpoints="
        + endpoints
        + "]";
  }

  private static void requireKey(String name, String base64) {
    if (decodedLength(base64) != KEY_BYTES) {
      throw new IllegalArgumentException(name + " must be set to 32 random bytes in base64");
    }
  }

  private static int decodedLength(String base64) {
    if (base64 == null) {
      return 0;
    }
    try {
      return Base64.getDecoder().decode(base64).length;
    } catch (IllegalArgumentException e) {
      return 0;
    }
  }

  /**
   * @param allowHttp also accept {@code http://} subscriber URLs; for local development only
   * @param secretOverlap how long the old signing secret keeps working after a rotation
   */
  public record Endpoints(
      @DefaultValue("false") boolean allowHttp, @DefaultValue("24h") Duration secretOverlap) {}
}
