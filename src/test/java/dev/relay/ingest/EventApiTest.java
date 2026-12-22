package dev.relay.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;

@ApiTest
class EventApiTest {

  private static final String ORDER =
      """
      {"type": "order.created", "payload": {"orderId": 42, "currency": "INR"}}
      """;

  @Autowired Api api;
  @Autowired JdbcTemplate jdbc;
  @Autowired MockMvc mvc;

  private Api.Tenant tenant;

  @BeforeEach
  void createTenant() {
    tenant = api.createTenant();
  }

  @Test
  void acceptsAnEventAndQueuesItForPublishing() {
    var response = api.postEvent(tenant.key(), "order-42", ORDER);

    assertThat(response.status()).isEqualTo(202);
    assertThat(response.string("/type")).isEqualTo("order.created");
    assertThat(response.string("/createdAt")).isNotEmpty();
    assertThat(response.raw().getHeader("Idempotency-Replayed")).isNull();
    UUID id = UUID.fromString(response.string("/id"));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM outbox WHERE event_id = ? AND published_at IS NULL",
                Integer.class,
                id))
        .isEqualTo(1);
  }

  @Test
  void aRepeatedKeyReturnsTheOriginalEvent() {
    var first = api.postEvent(tenant.key(), "order-42", ORDER);
    // The same content, written differently.
    var second =
        api.postEvent(
            tenant.key(),
            "order-42",
            "{\"payload\":{\"currency\":\"INR\",\"orderId\":42},\"type\":\"order.created\"}");

    assertThat(second.status()).isEqualTo(202);
    assertThat(second.text()).isEqualTo(first.text());
    assertThat(second.raw().getHeader("Idempotency-Replayed")).isEqualTo("true");
    assertThat(eventCount(tenant)).isEqualTo(1);
    assertThat(outboxCount(tenant)).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"type\": \"order.created\", \"payload\": {\"orderId\": 43, \"currency\": \"INR\"}}",
        "{\"type\": \"order.paid\", \"payload\": {\"orderId\": 42, \"currency\": \"INR\"}}"
      })
  void refusesAKeyReusedForDifferentContent(String differentBody) {
    api.postEvent(tenant.key(), "order-42", ORDER);

    var response = api.postEvent(tenant.key(), "order-42", differentBody);

    assertThat(response.status()).isEqualTo(422);
    assertThat(eventCount(tenant)).isEqualTo(1);
  }

  @Test
  void twoTenantsCanUseTheSameKey() {
    var other = api.createTenant();

    var first = api.postEvent(tenant.key(), "order-42", ORDER);
    var second = api.postEvent(other.key(), "order-42", ORDER);

    assertThat(second.status()).isEqualTo(202);
    assertThat(second.string("/id")).isNotEqualTo(first.string("/id"));
  }

  @Test
  void identicalRequestsAtTheSameMomentCreateOneEvent() throws Exception {
    int requests = 20;
    var barrier = new CyclicBarrier(requests);
    Callable<Api.Response> send =
        () -> {
          barrier.await();
          return api.postEvent(tenant.key(), "order-42", ORDER);
        };

    try (var pool = Executors.newFixedThreadPool(requests)) {
      var results = pool.invokeAll(IntStream.range(0, requests).mapToObj(i -> send).toList());
      String id = results.getFirst().get().string("/id");
      for (var result : results) {
        assertThat(result.get().status()).isEqualTo(202);
        assertThat(result.get().string("/id")).isEqualTo(id);
      }
    }

    assertThat(eventCount(tenant)).isEqualTo(1);
    assertThat(outboxCount(tenant)).isEqualTo(1);
  }

  @Test
  void savesNoEventWhenTheOutboxRowFails() {
    jdbc.execute("ALTER TABLE outbox ADD CONSTRAINT always_fails CHECK (false) NOT VALID");
    try {
      assertThat(api.postEvent(tenant.key(), "order-42", ORDER).status()).isEqualTo(500);
    } finally {
      jdbc.execute("ALTER TABLE outbox DROP CONSTRAINT always_fails");
    }

    assertThat(eventCount(tenant)).isZero();
    assertThat(api.postEvent(tenant.key(), "order-42", ORDER).status()).isEqualTo(202);
  }

  @Test
  void keepsDecimalsExactly() {
    api.postEvent(
        tenant.key(),
        "order-42",
        "{\"type\": \"a\", \"payload\": {\"total\": 19.90, \"rate\": 1234567890.12345678901234567890}}");

    String stored =
        jdbc.queryForObject(
            "SELECT payload::text FROM events WHERE tenant_id = ?", String.class, tenant.id());
    assertThat(stored).contains("19.90").contains("1234567890.12345678901234567890");
  }

  @Test
  void requiresAnIdempotencyKey() {
    var response = api.post(tenant.key(), "/v1/events", ORDER);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.string("/errors/0/field")).isEqualTo("Idempotency-Key");
  }

  @Test
  void refusesAnInvalidIdempotencyKey() {
    for (String key : List.of("", "   ", "k".repeat(256), "caf\u00e9", "a\tb")) {
      var response = api.postEvent(tenant.key(), key, ORDER);

      assertThat(response.status()).as("key '%s'", key).isEqualTo(400);
      assertThat(response.string("/errors/0/field")).isEqualTo("Idempotency-Key");
    }
    assertThat(api.postEvent(tenant.key(), "k".repeat(255), ORDER).status()).isEqualTo(202);
  }

  @Test
  void refusesAMissingOrInvalidType() {
    for (String body : List.of("{\"payload\": {}}", "{\"type\": \"Bad Type\", \"payload\": {}}")) {
      var response = api.postEvent(tenant.key(), "order-42", body);

      assertThat(response.status()).isEqualTo(400);
      assertThat(response.string("/errors/0/field")).isEqualTo("type");
    }
  }

  @Test
  void refusesAMissingPayload() {
    for (String body : List.of("{\"type\": \"a\"}", "{\"type\": \"a\", \"payload\": null}")) {
      var response = api.postEvent(tenant.key(), "order-42", body);

      assertThat(response.status()).isEqualTo(400);
      assertThat(response.string("/errors/0/field")).isEqualTo("payload");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"[]", "\"text\"", "1", "{\"\\ud83d\": 1}"})
  void refusesAPayloadThatIsNotAValidObject(String payload) {
    String body = "{\"type\": \"a\", \"payload\": " + payload + "}";

    assertThat(api.postEvent(tenant.key(), "order-42", body).status()).isEqualTo(400);
  }

  /**
   * Valid JSON that would fail to store, be stored differently (half an emoji becomes "?"), or grow
   * to gigabytes when read back.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"a\": \"x\\u0000y\"}",
        "{\"a\": \"x\\ud83d\"}",
        "{\"\\u0000\": 1}",
        "{\"a\": [{\"b\": \"\\ude00\"}]}",
        "{\"a\": 1e200000}",
        "{\"a\": 1e100000}",
        "{\"a\": 1e-100000}"
      })
  void refusesAPayloadThatCouldNotBeDeliveredUnchanged(String payload) {
    String body = "{\"type\": \"a\", \"payload\": " + payload + "}";

    var response = api.postEvent(tenant.key(), "order-42", body);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.string("/errors/0/field")).isEqualTo("payload");
  }

  @Test
  void refusesABodyOver256Kilobytes() {
    String tooBig = body(256 * 1024 + 1);
    String largest = body(256 * 1024);

    var response = api.postEvent(tenant.key(), "too-big", tooBig);

    assertThat(response.status()).isEqualTo(413);
    assertThat(response.raw().getContentType()).isEqualTo("application/problem+json");
    assertThat(api.postEvent(tenant.key(), "largest", largest).status()).isEqualTo(202);
  }

  /** A chunked request declares no length, so the limit is only noticed while reading the JSON. */
  @Test
  void refusesAChunkedBodyOver256Kilobytes() throws Exception {
    String tooBig = body(256 * 1024 + 1);

    var response =
        mvc.perform(
                context -> {
                  var request =
                      new MockHttpServletRequest(context, "POST", "/v1/events") {
                        @Override
                        public long getContentLengthLong() {
                          return -1;
                        }
                      };
                  request.addHeader("Authorization", "Bearer " + tenant.key());
                  request.addHeader("Idempotency-Key", "chunked");
                  request.setContentType("application/json");
                  request.setContent(tooBig.getBytes(StandardCharsets.UTF_8));
                  return request;
                })
            .andReturn()
            .getResponse();

    assertThat(response.getStatus()).isEqualTo(413);
  }

  @Test
  void keepsEmojiAndOtherLanguages() {
    api.postEvent(
        tenant.key(),
        "order-42",
        "{\"type\": \"a\", \"payload\": {\"a\": \"\\ud83d\\ude00 \u0928\u092e\u0938\u094d\u0924\u0947\"}}");

    assertThat(
            jdbc.queryForObject(
                "SELECT payload->>'a' FROM events WHERE tenant_id = ?", String.class, tenant.id()))
        .isEqualTo("\ud83d\ude00 \u0928\u092e\u0938\u094d\u0924\u0947");
  }

  private static String body(int bytes) {
    String start = "{\"type\": \"a\", \"payload\": {\"a\": \"";
    String end = "\"}}";
    return start + "x".repeat(bytes - start.length() - end.length()) + end;
  }

  private int eventCount(Api.Tenant owner) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM events WHERE tenant_id = ?", Integer.class, owner.id());
  }

  private int outboxCount(Api.Tenant owner) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM outbox o JOIN events e ON e.id = o.event_id WHERE e.tenant_id = ?",
        Integer.class,
        owner.id());
  }
}
