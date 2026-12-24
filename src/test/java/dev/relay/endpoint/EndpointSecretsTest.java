package dev.relay.endpoint;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Records print all their fields by default, so one log line could reveal a secret. */
class EndpointSecretsTest {

  private static final String SECRET = "whsec_do-not-print";

  @Test
  void aDeliveryTargetNeverPrintsItsSecrets() {
    var target = new DeliveryTarget("https://example.com", List.of(SECRET), false);

    assertThat(target.toString()).doesNotContain(SECRET).contains("https://example.com");
  }

  @Test
  void aNewEndpointNeverPrintsItsSecret() {
    var endpoint =
        new Endpoint(UUID.randomUUID(), "https://example.com", List.of("a"), Instant.now());

    assertThat(new EndpointWithSecret(endpoint, SECRET).toString())
        .doesNotContain(SECRET)
        .contains(endpoint.getId().toString());
  }
}
