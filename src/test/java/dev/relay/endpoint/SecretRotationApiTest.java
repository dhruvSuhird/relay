package dev.relay.endpoint;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@ApiTest
class SecretRotationApiTest {

  @Autowired Api api;
  @Autowired JdbcTemplate jdbc;
  @Autowired EndpointDirectory endpoints;

  private Api.Tenant tenant;
  private UUID endpoint;
  private String original;

  @BeforeEach
  void createEndpoint() {
    tenant = api.createTenant();
    var created =
        api.post(
            tenant.key(),
            "/v1/endpoints",
            "{\"url\": \"https://example.com\", \"eventTypes\": [\"a\"]}");
    endpoint = UUID.fromString(created.string("/id"));
    original = created.string("/signingSecret");
  }

  @Test
  void bothSecretsAreUsedForADay() {
    assertThat(signingSecrets()).containsExactly(original);

    var response = rotate();

    assertThat(response.status()).isEqualTo(200);
    String rotated = response.string("/signingSecret");
    assertThat(rotated).matches("whsec_[A-Za-z0-9_-]{43}").isNotEqualTo(original);
    assertThat(signingSecrets()).containsExactly(rotated, original);
    assertThat(
            Duration.between(
                Instant.now(), Instant.parse(response.string("/previousSecretExpiresAt"))))
        .isBetween(Duration.ofHours(23), Duration.ofHours(24));
  }

  @Test
  void theOldSecretIsNoLongerUsedAfterThat() {
    String rotated = rotate().string("/signingSecret");
    jdbc.update(
        "UPDATE endpoints SET previous_secret_expires_at = now() - interval '1 second' WHERE id = ?",
        endpoint);

    assertThat(signingSecrets()).containsExactly(rotated);
  }

  @Test
  void aSecondRotationDropsTheOldestSecret() {
    String second = rotate().string("/signingSecret");
    String third = rotate().string("/signingSecret");

    assertThat(signingSecrets()).containsExactly(third, second);
  }

  /** Both callers get a secret, so both secrets have to work. */
  @Test
  void twoRotationsAtOnceBothReturnASecretThatWorks() throws Exception {
    Callable<String> call = () -> rotate().string("/signingSecret");
    try (var pool = Executors.newFixedThreadPool(2)) {
      for (int round = 0; round < 10; round++) {
        var results = pool.invokeAll(List.of(call, call));

        assertThat(signingSecrets())
            .containsExactlyInAnyOrder(results.get(0).get(), results.get(1).get());
      }
    }
  }

  @Test
  void storesNeitherSecretInPlainText() {
    String rotated = rotate().string("/signingSecret");

    var row =
        jdbc.queryForMap(
            "SELECT secret_enc, previous_secret_enc FROM endpoints WHERE id = ?", endpoint);

    assertThat(row.values())
        .hasSize(2)
        .allSatisfy(value ->
            assertThat(new String((byte[]) value, StandardCharsets.ISO_8859_1))
                .doesNotContain("whsec_", original, rotated));
    assertThat(api.get(tenant.key(), "/v1/endpoints/" + endpoint).text())
        .doesNotContainIgnoringCase("secret");
  }

  @Test
  void anotherTenantsOrADeletedEndpointIsNotFound() {
    String path = "/v1/endpoints/" + endpoint + "/rotate-secret";
    assertThat(api.post(api.createTenant().key(), path, null).status()).isEqualTo(404);
    assertThat(signingSecrets()).containsExactly(original);

    api.delete(tenant.key(), "/v1/endpoints/" + endpoint);
    assertThat(rotate().status()).isEqualTo(404);
  }

  private Api.Response rotate() {
    return api.post(tenant.key(), "/v1/endpoints/" + endpoint + "/rotate-secret", null);
  }

  private List<String> signingSecrets() {
    return endpoints.findTarget(endpoint).orElseThrow().signingSecrets();
  }
}
