package dev.relay.common.security;

import dev.relay.common.config.RelayProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.stereotype.Component;

/** Checks the single platform admin key, which is only good for getting a token. */
@Component
class AdminKeyVerifier {

  private final byte[] adminKey;

  AdminKeyVerifier(RelayProperties properties) {
    this.adminKey = properties.adminKey().getBytes(StandardCharsets.UTF_8);
  }

  boolean isAdminKey(String key) {
    return MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8), adminKey);
  }
}
