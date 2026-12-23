package dev.relay.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

/** Registers endpoints that point at a fake subscriber on localhost. */
@TestComponent
public class Subscribers {

  private final Api api;
  private final JdbcTemplate jdbc;

  Subscribers(Api api, JdbcTemplate jdbc) {
    this.api = api;
    this.jdbc = jdbc;
  }

  public record Endpoint(UUID id, String secret) {}

  /** Goes through the API, then swaps in the http URL that the API would rightly refuse. */
  public Endpoint register(Api.Tenant tenant, String url, String eventType) {
    var created =
        api.post(
            tenant.key(),
            "/v1/endpoints",
            "{\"url\": \"https://example.com\", \"eventTypes\": [\"" + eventType + "\"]}");
    assertThat(created.status()).as(created.text()).isEqualTo(201);
    UUID id = UUID.fromString(created.string("/id"));
    jdbc.update("UPDATE endpoints SET url = ? WHERE id = ?", url, id);
    return new Endpoint(id, created.string("/signingSecret"));
  }
}
