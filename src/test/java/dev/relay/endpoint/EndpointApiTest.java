package dev.relay.endpoint;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.common.crypto.SecretCipher;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@ApiTest
class EndpointApiTest {

  private static final String VALID =
      """
      {"url": "https://example.com/hooks", "eventTypes": ["order.created", "order.paid"]}
      """;

  @Autowired Api api;
  @Autowired JdbcTemplate jdbc;

  private Api.Tenant tenant;

  @BeforeEach
  void createTenant() {
    tenant = api.createTenant();
  }

  @Test
  void createsAnEndpointAndShowsTheSecretOnce() {
    var created = api.post(tenant.key(), "/v1/endpoints", VALID);

    assertThat(created.status()).isEqualTo(201);
    assertThat(created.string("/url")).isEqualTo("https://example.com/hooks");
    assertThat(created.string("/eventTypes/1")).isEqualTo("order.paid");
    assertThat(created.string("/status")).isEqualTo("ACTIVE");
    assertThat(created.string("/signingSecret")).matches("whsec_[A-Za-z0-9_-]{43}");
    String path = "/v1/endpoints/" + created.string("/id");
    assertThat(created.raw().getHeader("Location")).isEqualTo(path);

    var read = api.get(tenant.key(), path);
    assertThat(read.status()).isEqualTo(200);
    assertThat(read.string("/createdAt")).isEqualTo(created.string("/createdAt"));
    assertThat(read.text()).doesNotContainIgnoringCase("secret");
    assertThat(api.get(tenant.key(), "/v1/endpoints").text()).doesNotContainIgnoringCase("secret");
  }

  @Test
  void storesTheSecretEncryptedForThatEndpoint() {
    var created = api.post(tenant.key(), "/v1/endpoints", VALID);
    UUID id = UUID.fromString(created.string("/id"));

    byte[] stored =
        jdbc.queryForObject("SELECT secret_enc FROM endpoints WHERE id = ?", byte[].class, id);

    assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("whsec_");
    var cipher = new SecretCipher(Base64.getDecoder().decode(Api.ENCRYPTION_KEY));
    assertThat(cipher.decrypt(stored, id)).isEqualTo(created.string("/signingSecret"));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"eventTypes\": [\"a\"]} | url",
        "{\"url\": \"http://example.com\", \"eventTypes\": [\"a\"]} | url",
        "{\"url\": \"https://example.com\"} | eventTypes",
        "{\"url\": \"https://example.com\", \"eventTypes\": []} | eventTypes",
        "{\"url\": \"https://example.com\", \"eventTypes\": [\"Bad Type\"]} | eventTypes[0]",
        "{\"url\": \"https://example.com\", \"eventTypes\": [null]} | eventTypes[0]"
      })
  void refusesInvalidInput(String body, String field) {
    var response = api.post(tenant.key(), "/v1/endpoints", body);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.string("/errors/0/field")).isEqualTo(field);
  }

  @Test
  void refusesAUrlOver2048Characters() {
    String url = "https://example.com/" + "a".repeat(2048);
    String body = "{\"url\": \"" + url + "\", \"eventTypes\": [\"a\"]}";

    assertThat(api.post(tenant.key(), "/v1/endpoints", body).status()).isEqualTo(400);
  }

  @Test
  void savesNothingWhenTheClientCannotReadTheResponse() {
    var response = api.postAccepting("text/plain", tenant.key(), "/v1/endpoints", VALID);

    assertThat(response.status()).isEqualTo(406);
    assertThat(api.get(tenant.key(), "/v1/endpoints").size("/items")).isZero();
  }

  @Test
  void refusesUnreadableJson() {
    var response = api.post(tenant.key(), "/v1/endpoints", "{not json");

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.raw().getContentType()).isEqualTo("application/problem+json");
  }

  @Test
  void storesRepeatedEventTypesOnce() {
    var created =
        api.post(
            tenant.key(),
            "/v1/endpoints",
            "{\"url\": \"https://example.com\", \"eventTypes\": [\"a\", \"b\", \"a\"]}");

    assertThat(created.size("/eventTypes")).isEqualTo(2);
  }

  @Test
  void changesOnlyTheFieldsSent() {
    String path = createEndpoint(tenant);

    api.patch(tenant.key(), path, "{\"url\": \"https://example.org/new\"}");
    api.patch(tenant.key(), path, "{\"eventTypes\": [\"invoice.sent\"]}");
    var last = api.patch(tenant.key(), path, "{\"status\": \"PAUSED\"}");

    assertThat(last.status()).isEqualTo(200);
    var saved = api.get(tenant.key(), path);
    assertThat(saved.string("/url")).isEqualTo("https://example.org/new");
    assertThat(saved.size("/eventTypes")).isEqualTo(1);
    assertThat(saved.string("/eventTypes/0")).isEqualTo("invoice.sent");
    assertThat(saved.string("/status")).isEqualTo("PAUSED");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"url\": \"http://example.com\"}",
        "{\"eventTypes\": []}",
        "{\"status\": \"FAILING\"}",
        "{\"status\": \"UNKNOWN\"}"
      })
  void refusesInvalidChanges(String body) {
    String path = createEndpoint(tenant);

    assertThat(api.patch(tenant.key(), path, body).status()).isEqualTo(400);

    var saved = api.get(tenant.key(), path);
    assertThat(saved.string("/url")).isEqualTo("https://example.com/hooks");
    assertThat(saved.string("/status")).isEqualTo("ACTIVE");
  }

  @Test
  void aDeletedEndpointDisappearsButItsRowStays() {
    String path = createEndpoint(tenant);

    assertThat(api.delete(tenant.key(), path).status()).isEqualTo(204);

    assertThat(api.get(tenant.key(), path).status()).isEqualTo(404);
    assertThat(api.patch(tenant.key(), path, "{}").status()).isEqualTo(404);
    assertThat(api.delete(tenant.key(), path).status()).isEqualTo(404);
    assertThat(api.get(tenant.key(), "/v1/endpoints").size("/items")).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM endpoints WHERE tenant_id = ?", Integer.class, tenant.id()))
        .isEqualTo(1);
  }

  @Test
  void anotherTenantsEndpointIsNotFound() {
    String path = createEndpoint(tenant);
    var other = api.createTenant();

    assertThat(api.get(other.key(), path).status()).isEqualTo(404);
    assertThat(api.patch(other.key(), path, "{\"status\": \"PAUSED\"}").status()).isEqualTo(404);
    assertThat(api.delete(other.key(), path).status()).isEqualTo(404);
    assertThat(api.get(other.key(), "/v1/endpoints").size("/items")).isZero();
    assertThat(api.get(tenant.key(), path).string("/status")).isEqualTo("ACTIVE");
  }

  private String createEndpoint(Api.Tenant owner) {
    var created = api.post(owner.key(), "/v1/endpoints", VALID);
    assertThat(created.status()).as(created.text()).isEqualTo(201);
    return "/v1/endpoints/" + created.string("/id");
  }
}
