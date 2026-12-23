package dev.relay.endpoint;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.endpoint.EndpointDtos.CreatedEndpointResponse;
import dev.relay.endpoint.EndpointDtos.RotatedSecretResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EndpointDtosTest {

  /** Spring logs response bodies with toString when web logging is turned up. */
  @Test
  void responseNeverPrintsTheSigningSecret() {
    UUID id = UUID.randomUUID();
    var response =
        new CreatedEndpointResponse(
            id,
            "https://example.com",
            List.of("a"),
            EndpointStatus.ACTIVE,
            Instant.now(),
            Instant.now(),
            "whsec_full");

    var rotated = new RotatedSecretResponse(id, "whsec_full", Instant.now());

    assertThat(response.toString()).contains(id.toString()).doesNotContain("whsec_full");
    assertThat(rotated.toString()).contains(id.toString()).doesNotContain("whsec_full");
  }
}
