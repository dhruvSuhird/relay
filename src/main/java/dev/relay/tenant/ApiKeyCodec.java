package dev.relay.tenant;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Creates and checks API keys of the form {@code rly_<prefix>_<secret>}.
 *
 * <p>The prefix is public and finds the row. The secret is 256 random bits, so a fast hash is
 * enough: there is nothing to guess. A slow hash such as bcrypt is for passwords people choose.
 */
@Component
class ApiKeyCodec {

  private static final Pattern FORMAT = Pattern.compile("rly_([0-9a-f]{12})_[A-Za-z0-9_-]{43}");
  private static final int PREFIX_BYTES = 6;
  private static final int SECRET_BYTES = 32;

  private final SecureRandom random = new SecureRandom();

  GeneratedApiKey generate() {
    String prefix = HexFormat.of().formatHex(randomBytes(PREFIX_BYTES));
    String secret =
        Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(SECRET_BYTES));
    String plaintext = "rly_" + prefix + "_" + secret;
    return new GeneratedApiKey(plaintext, prefix, hash(plaintext));
  }

  /** Empty when the value isn't shaped like one of our keys, so no database lookup is needed. */
  Optional<String> prefixOf(String key) {
    if (key == null) {
      return Optional.empty();
    }
    Matcher matcher = FORMAT.matcher(key);
    return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
  }

  String hash(String key) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every JDK must provide SHA-256", e);
    }
  }

  /** Takes the same time wherever the first difference is, so timing reveals nothing. */
  boolean matches(String key, String expectedHash) {
    return MessageDigest.isEqual(
        hash(key).getBytes(StandardCharsets.US_ASCII),
        expectedHash.getBytes(StandardCharsets.US_ASCII));
  }

  private byte[] randomBytes(int length) {
    byte[] bytes = new byte[length];
    random.nextBytes(bytes);
    return bytes;
  }
}
