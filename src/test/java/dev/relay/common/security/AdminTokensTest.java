package dev.relay.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class AdminTokensTest {

  private static final byte[] KEY = "a-32-byte-key-for-signing-tokens".getBytes();
  private static final byte[] OTHER_KEY = "another-32-byte-key-for-signing!".getBytes();

  private final AdminTokens tokens = new AdminTokens(KEY, Clock.systemUTC());

  @Test
  void acceptsItsOwnToken() {
    var issued = tokens.issue();

    assertThat(tokens.isValid(issued.token())).isTrue();
    assertThat(Duration.between(Instant.now(), issued.expiresAt()))
        .isBetween(Duration.ofMinutes(29), Duration.ofMinutes(30));
  }

  @Test
  void aTokenNeverPrintsItself() {
    var issued = tokens.issue();

    assertThat(issued.toString()).doesNotContain(issued.token());
  }

  @Test
  void refusesAnExpiredToken() {
    assertThat(tokens.isValid(issuedAgo(Duration.ofMinutes(29)))).isTrue();
    // Instances may disagree about the time by up to a minute.
    assertThat(tokens.isValid(issuedAgo(Duration.ofMinutes(32)))).isFalse();
  }

  @Test
  void refusesATokenSignedWithAnotherKey() {
    String foreign = new AdminTokens(OTHER_KEY, Clock.systemUTC()).issue().token();

    assertThat(tokens.isValid(foreign)).isFalse();
  }

  @Test
  void refusesAnAlteredToken() {
    String[] parts = tokens.issue().token().split("\\.");
    String longer = decode(parts[1]).replaceAll("\"exp\":\\d+", "\"exp\":4102444800");
    assertThat(longer).contains("4102444800");

    assertThat(tokens.isValid(parts[0] + "." + encode(longer) + "." + parts[2])).isFalse();
  }

  /** The "none" algorithm is a classic hole: a token that says it needs no signature. */
  @Test
  void refusesAnUnsignedToken() {
    String claims = tokens.issue().token().split("\\.")[1];

    assertThat(tokens.isValid(encode("{\"alg\":\"none\"}") + "." + claims + ".")).isFalse();
  }

  @Test
  void refusesWhatIsNotAToken() {
    for (String text : new String[] {"", ".", "a.b.c", "garbage"}) {
      assertThat(tokens.isValid(text)).as(text).isFalse();
    }
  }

  private static String issuedAgo(Duration ago) {
    var past = Clock.fixed(Instant.now().minus(ago), ZoneOffset.UTC);
    return new AdminTokens(KEY, past).issue().token();
  }

  private static String decode(String part) {
    return new String(Base64.getUrlDecoder().decode(part), StandardCharsets.UTF_8);
  }

  private static String encode(String text) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(text.getBytes(StandardCharsets.UTF_8));
  }
}
