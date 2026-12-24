package dev.relay.delivery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Deliveries;
import dev.relay.support.Subscribers;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Calls the worker directly, so each test controls exactly when a delivery is processed. */
@ApiTest
class DeliveryWorkerApiTest {

  @RegisterExtension
  static WireMockExtension subscriber =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired Deliveries deliveries;
  @Autowired JdbcTemplate jdbc;
  @Autowired DeliveryWorker worker;

  private Api.Tenant tenant;
  private Subscribers.Endpoint endpoint;
  private UUID delivery;

  @BeforeEach
  void createPendingDelivery() {
    tenant = api.createTenant();
    endpoint = subscribers.register(tenant, subscriber.baseUrl() + "/hooks", "order.created");
    delivery = deliveries.add(tenant, endpoint);
  }

  @Test
  void recordsASuccess() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(201)));

    process(delivery);

    var item = api.get(tenant.key(), "/v1/deliveries");
    assertThat(item.status()).isEqualTo(200);
    assertThat(item.string("/items/0/id")).isEqualTo(delivery.toString());
    assertThat(item.string("/items/0/endpointId")).isEqualTo(endpoint.id().toString());
    assertThat(item.string("/items/0/status")).isEqualTo("SUCCEEDED");
    assertThat(item.string("/items/0/attemptCount")).isEqualTo("1");
    assertThat(item.string("/items/0/lastStatusCode")).isEqualTo("201");
    var attempts = attempts();
    assertThat(attempts.size("/items")).isEqualTo(1);
    assertThat(attempts.string("/items/0/attemptNumber")).isEqualTo("1");
    assertThat(attempts.string("/items/0/statusCode")).isEqualTo("201");
    assertThat(attempts.body().at("/items/0/error").isNull()).isTrue();
    assertThat(attempts.body().at("/items/0/latencyMs").isNumber()).isTrue();
  }

  @Test
  void carriesASignatureForEachSecretAfterARotation() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    api.post(tenant.key(), "/v1/endpoints/" + endpoint.id() + "/rotate-secret", null);

    process(delivery);

    var request = subscriber.getAllServeEvents().getFirst().getRequest();
    byte[] body = request.getBody();
    long timestamp = Long.parseLong(request.getHeader("Relay-Timestamp"));
    assertThat(request.getHeader("Relay-Signature"))
        .matches("v1=[0-9a-f]{64},v1=[0-9a-f]{64}")
        .endsWith("," + WebhookSigner.sign(List.of(endpoint.secret()), timestamp, body));
  }

  @Test
  void recordsAFailureAndLeavesItForARetry() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500).withBody("secret")));

    process(delivery);

    assertThat(status()).isEqualTo("RETRY_SCHEDULED");
    assertThat(attempts().string("/items/0/statusCode")).isEqualTo("500");
    assertThat(attempts().string("/items/0/error")).contains("500");
    assertThat(attempts().text()).doesNotContain("secret");
  }

  @Test
  void schedulesTheFirstRetryFiveToTenSecondsLater() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500)));
    Instant before = Instant.now();

    process(delivery);

    String next = api.get(tenant.key(), "/v1/deliveries").string("/items/0/nextRetryAt");
    assertThat(Duration.between(before, Instant.parse(next)))
        .isBetween(Duration.ofSeconds(5), Duration.ofSeconds(12));
  }

  /** Otherwise everything that failed together would come back together. */
  @Test
  void spreadsTheRetriesOut() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500)));
    Set<Long> pauses = new HashSet<>();
    for (int i = 0; i < 5; i++) {
      UUID id = deliveries.add(tenant, endpoint);
      process(id);
      pauses.add(
          jdbc.queryForObject(
              """
              SELECT extract(epoch FROM next_retry_at - updated_at) * 1000
              FROM deliveries WHERE id = ?
              """,
              Long.class,
              id));
    }

    assertThat(pauses).hasSizeGreaterThan(1);
  }

  @Test
  void givesUpAfterTheTenthAttempt() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500)));
    deliveries.setAttempts(delivery, 9);

    process(delivery);

    var item = api.get(tenant.key(), "/v1/deliveries");
    assertThat(item.string("/items/0/status")).isEqualTo("DEAD");
    assertThat(item.string("/items/0/lastError")).contains("500");
    assertThat(item.body().at("/items/0/nextRetryAt").isNull()).isTrue();
    assertThat(attempts().string("/items/0/attemptNumber")).isEqualTo("10");
  }

  @Test
  void recordsAnAttemptWithoutAnyAnswer() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok().withFixedDelay(3000)));

    process(delivery);

    assertThat(status()).isEqualTo("RETRY_SCHEDULED");
    assertThat(attempts().body().at("/items/0/statusCode").isNull()).isTrue();
    assertThat(attempts().string("/items/0/error")).containsIgnoringCase("timed out");
  }

  @Test
  void sendsOnceWhenTheSameMessageArrivesTwice() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));

    process(delivery);
    process(delivery);

    subscriber.verify(1, anyRequestedFor(anyUrl()));
    assertThat(attempts().size("/items")).isEqualTo(1);
  }

  @Test
  void doesNotSendWhileAnotherWorkerHoldsTheClaim() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    deliveries.claim(delivery, Duration.ofSeconds(20));

    process(delivery);

    subscriber.verify(0, anyRequestedFor(anyUrl()));
    assertThat(status()).isEqualTo("IN_FLIGHT");
  }

  @Test
  void doesNotSendToAPausedEndpoint() {
    api.patch(tenant.key(), "/v1/endpoints/" + endpoint.id(), "{\"status\": \"PAUSED\"}");

    process(delivery);

    assertDeadWithoutSending();
  }

  @Test
  void doesNotSendToADeletedEndpoint() {
    api.delete(tenant.key(), "/v1/endpoints/" + endpoint.id());

    process(delivery);

    assertDeadWithoutSending();
  }

  @Test
  void aFifthFailureInARowAsksForADiagnosis() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500)));
    for (int i = 0; i < 4; i++) {
      process(deliveries.add(tenant, endpoint));
    }
    assertThat(diagnoses()).isZero();

    process(delivery);

    assertThat(diagnoses()).isEqualTo(1);
  }

  private int diagnoses() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM diagnoses WHERE endpoint_id = ? AND status = 'WAITING'",
        Integer.class,
        endpoint.id());
  }

  /** Must not throw: an error here would block every other endpoint in the Kafka partition. */
  @Test
  void recordsAFailureWhenTheSigningSecretCannotBeRead() {
    jdbc.update("UPDATE endpoints SET secret_enc = '\\x0102' WHERE id = ?", endpoint.id());

    process(delivery);

    subscriber.verify(0, anyRequestedFor(anyUrl()));
    assertThat(status()).isEqualTo("RETRY_SCHEDULED");
    assertThat(attempts().string("/items/0/error")).contains("signing secret");
  }

  @Test
  void ignoresADeliveryThatDoesNotExist() {
    process(UUID.randomUUID());

    subscriber.verify(0, anyRequestedFor(anyUrl()));
  }

  @Test
  void filtersTheListByStatus() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    process(delivery);
    UUID waiting = deliveries.add(tenant, endpoint);

    assertThat(api.get(tenant.key(), "/v1/deliveries").size("/items")).isEqualTo(2);
    var pending = api.get(tenant.key(), "/v1/deliveries?status=PENDING");
    assertThat(pending.size("/items")).isEqualTo(1);
    assertThat(pending.string("/items/0/id")).isEqualTo(waiting.toString());
    assertThat(pending.string("/totalItems")).isEqualTo("1");
    assertThat(api.get(tenant.key(), "/v1/deliveries?status=NOPE").status()).isEqualTo(400);
    assertThat(api.get(tenant.key(), "/v1/deliveries?size=1&page=1").size("/items")).isEqualTo(1);
  }

  @Test
  void anotherTenantSeesNothing() {
    var other = api.createTenant();

    assertThat(api.get(other.key(), "/v1/deliveries").size("/items")).isZero();
    assertThat(api.get(other.key(), "/v1/deliveries/" + delivery + "/attempts").status())
        .isEqualTo(404);
    assertThat(attempts().size("/items")).isZero();
  }

  private void assertDeadWithoutSending() {
    subscriber.verify(0, anyRequestedFor(anyUrl()));
    assertThat(status()).isEqualTo("DEAD");
    assertThat(attempts().size("/items")).isZero();
    assertThat(api.get(tenant.key(), "/v1/deliveries").string("/items/0/lastError"))
        .contains("paused or deleted");
  }

  private void process(UUID id) {
    worker
        .prepare(new DeliveryMessage(id, tenant.id(), id, endpoint.id()))
        .ifPresent(Runnable::run);
  }

  private String status() {
    return jdbc.queryForObject(
        "SELECT status FROM deliveries WHERE id = ?", String.class, delivery);
  }

  private Api.Response attempts() {
    return api.get(tenant.key(), "/v1/deliveries/" + delivery + "/attempts");
  }
}
