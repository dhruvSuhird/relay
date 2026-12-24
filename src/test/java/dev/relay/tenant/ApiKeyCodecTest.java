package dev.relay.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ApiKeyCodecTest {

  private final ApiKeyCodec codec = new ApiKeyCodec();

  @Test
  void generatesAKeyWithAReadablePrefixAnd256RandomBits() {
    GeneratedApiKey key = codec.generate();

    assertThat(key.plaintext()).matches("rly_[0-9a-f]{12}_[A-Za-z0-9_-]{43}");
    assertThat(key.plaintext()).startsWith("rly_" + key.prefix() + "_");
  }

  @Test
  void generatesADifferentKeyEachTime() {
    assertThat(codec.generate().plaintext()).isNotEqualTo(codec.generate().plaintext());
  }

  @Test
  void hashesWithSha256() {
    // Known SHA-256 test vector for "abc".
    assertThat(codec.hash("abc"))
        .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  }

  @Test
  void matchesOnlyTheOriginalKey() {
    GeneratedApiKey key = codec.generate();

    assertThat(codec.matches(key.plaintext(), key.hash())).isTrue();
    assertThat(codec.matches(codec.generate().plaintext(), key.hash())).isFalse();
  }

  @Test
  void readsThePrefixFromAKey() {
    String key = "rly_0123456789ab_" + "x".repeat(43);

    assertThat(codec.prefixOf(key)).contains("0123456789ab");
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {"", "rly_", "rly_0123456789ab_short", "sk_0123456789ab_xxxxxxxxxxxxxxxxxxxxx"})
  void findsNoPrefixInAMalformedKey(String key) {
    assertThat(codec.prefixOf(key)).isEmpty();
  }

  @Test
  void generatedKeyNeverPrintsItsPlaintext() {
    GeneratedApiKey key = codec.generate();

    assertThat(key.toString()).doesNotContain(key.plaintext()).contains(key.prefix());
    var tenant = new Tenant("Acme", Instant.now());
    var saved = new ApiKey(tenant, "Default", Role.TENANT_OWNER, key, Instant.now());
    assertThat(new CreatedApiKey(saved, key.plaintext()).toString())
        .doesNotContain(key.plaintext())
        .contains(key.prefix());
  }
}
