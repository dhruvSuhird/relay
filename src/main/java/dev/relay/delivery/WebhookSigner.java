package dev.relay.delivery;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signs a delivery, so the subscriber can tell that it came from Relay and wasn't changed.
 *
 * <p>The signature covers {@code <timestamp>.<body>}. With the timestamp inside, someone who
 * captures a request can't send it again later under a fresh timestamp. The {@code v1=} prefix
 * leaves room for another scheme later. After a rotation there is one signature per secret,
 * separated by commas, and the subscriber accepts any that matches.
 */
final class WebhookSigner {

  private static final String ALGORITHM = "HmacSHA256";

  private WebhookSigner() {}

  static String sign(List<String> secrets, long timestamp, byte[] body) {
    return secrets.stream()
        .map(secret -> sign(secret, timestamp, body))
        .collect(Collectors.joining(","));
  }

  private static String sign(String secret, long timestamp, byte[] body) {
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
      mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
      return "v1=" + HexFormat.of().formatHex(mac.doFinal(body));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Every JDK must provide HMAC-SHA256", e);
    }
  }
}
