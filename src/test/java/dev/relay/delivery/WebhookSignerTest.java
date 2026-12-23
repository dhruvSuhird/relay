package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class WebhookSignerTest {

  private static final byte[] BODY = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);

  /** Calculated with: printf '1797935199.{"id":"1"}' | openssl dgst -sha256 -hmac whsec_test */
  @Test
  void matchesASignatureMadeByOpenssl() {
    assertThat(WebhookSigner.sign(List.of("whsec_test"), 1_797_935_199L, BODY))
        .isEqualTo("v1=da0a4f357f2534e88e2c210733fddc4c567f5968f9e1d68c7d341a0906125a9e");
  }

  @Test
  void changesWithTheTimestampAndTheSecret() {
    String signature = WebhookSigner.sign(List.of("whsec_test"), 1_797_935_199L, BODY);

    assertThat(WebhookSigner.sign(List.of("whsec_test"), 1_797_935_200L, BODY))
        .isNotEqualTo(signature);
    assertThat(WebhookSigner.sign(List.of("whsec_other"), 1_797_935_199L, BODY))
        .isNotEqualTo(signature);
  }

  @Test
  void addsOneSignaturePerSecret() {
    String old = WebhookSigner.sign(List.of("whsec_old"), 1_797_935_199L, BODY);
    String current = WebhookSigner.sign(List.of("whsec_new"), 1_797_935_199L, BODY);

    assertThat(WebhookSigner.sign(List.of("whsec_new", "whsec_old"), 1_797_935_199L, BODY))
        .isEqualTo(current + "," + old);
  }
}
