package dev.relay.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SecretCipherTest {

  private static final UUID ENDPOINT = UUID.fromString("0192f0c1-2b3c-7d4e-8f50-617283940a1b");
  private static final UUID OTHER_ENDPOINT =
      UUID.fromString("0192f0c1-2b3c-7d4e-8f50-617283940a1c");

  private final SecretCipher cipher = new SecretCipher(keyOf((byte) 1));

  @Test
  void decryptsWhatItEncrypted() {
    byte[] encrypted = cipher.encrypt("whsec_example", ENDPOINT);

    assertThat(cipher.decrypt(encrypted, ENDPOINT)).isEqualTo("whsec_example");
  }

  @Test
  void outputDoesNotContainThePlaintext() {
    byte[] encrypted = cipher.encrypt("whsec_example", ENDPOINT);

    assertThat(new String(encrypted, StandardCharsets.ISO_8859_1)).doesNotContain("whsec_example");
  }

  @Test
  void encryptingTheSameValueTwiceGivesDifferentOutput() {
    assertThat(cipher.encrypt("whsec_example", ENDPOINT))
        .isNotEqualTo(cipher.encrypt("whsec_example", ENDPOINT));
  }

  @Test
  void rejectsTamperedData() {
    byte[] encrypted = cipher.encrypt("whsec_example", ENDPOINT);
    encrypted[encrypted.length - 1] ^= 1;

    assertThatThrownBy(() -> cipher.decrypt(encrypted, ENDPOINT))
        .isInstanceOf(SecretDecryptionException.class);
  }

  @Test
  void rejectsASecretCopiedFromAnotherEndpoint() {
    byte[] encrypted = cipher.encrypt("whsec_example", ENDPOINT);

    assertThatThrownBy(() -> cipher.decrypt(encrypted, OTHER_ENDPOINT))
        .isInstanceOf(SecretDecryptionException.class);
  }

  @Test
  void rejectsTheWrongKey() {
    byte[] encrypted = cipher.encrypt("whsec_example", ENDPOINT);

    assertThatThrownBy(() -> new SecretCipher(keyOf((byte) 2)).decrypt(encrypted, ENDPOINT))
        .isInstanceOf(SecretDecryptionException.class);
  }

  @Test
  void rejectsAnUnknownFormatVersion() {
    byte[] encrypted = cipher.encrypt("whsec_example", ENDPOINT);
    encrypted[0] = 9;

    assertThatThrownBy(() -> cipher.decrypt(encrypted, ENDPOINT))
        .isInstanceOf(SecretDecryptionException.class)
        .hasMessageContaining("version");
  }

  @Test
  void rejectsDataTooShortToBeValid() {
    assertThatThrownBy(() -> cipher.decrypt(new byte[] {1, 2, 3}, ENDPOINT))
        .isInstanceOf(SecretDecryptionException.class);
  }

  private static byte[] keyOf(byte fill) {
    byte[] key = new byte[32];
    Arrays.fill(key, fill);
    return key;
  }
}
