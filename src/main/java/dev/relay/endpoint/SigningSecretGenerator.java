package dev.relay.endpoint;

import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.stereotype.Component;

@Component
class SigningSecretGenerator {

  private static final int SECRET_BYTES = 32;

  private final SecureRandom random = new SecureRandom();

  String generate() {
    byte[] bytes = new byte[SECRET_BYTES];
    random.nextBytes(bytes);
    return "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
