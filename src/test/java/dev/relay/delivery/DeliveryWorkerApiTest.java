package dev.relay.delivery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Subscribers;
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
  @Autowired JdbcTemplate jdbc;
  @Autowired DeliveryWorker worker;

  private Api.Tenant tenant;
  private Subscribers.Endpoint endpoint;
  private UUID delivery;

  @BeforeEach
  void createPendingDelivery() {
    tenant = api.createTenant();
    endpoint = subscribers.register(tenant, subscriber.baseUrl() + "/hooks", "order.created");
    delivery = addDelivery("order-1");
  }

  @Test
  void recordsASuccess() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(201)));

    worker.process(delivery);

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
  void recordsAFailureAndLeavesItForARetry() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500).withBody("secret")));

    worker.process(delivery);

    assertThat(status()).isEqualTo("RETRY_SCHEDULED");
    assertThat(attempts().string("/items/0/statusCode")).isEqualTo("500");
    assertThat(attempts().string("/items/0/error")).contains("500");
    assertThat(attempts().text()).doesNotContain("secret");
  }

  @Test
  void recordsAnAttemptWithoutAnyAnswer() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok().withFixedDelay(3000)));

    worker.process(delivery);

    assertThat(status()).isEqualTo("RETRY_SCHEDULED");
    assertThat(attempts().body().at("/items/0/statusCode").isNull()).isTrue();
    assertThat(attempts().string("/items/0/error")).containsIgnoringCase("timed out");
  }

  @Test
  void sendsOnceWhenTheSameMessageArrivesTwice() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));

    worker.process(delivery);
    worker.process(delivery);

    subscriber.verify(1, anyRequestedFor(anyUrl()));
    assertThat(attempts().size("/items")).isEqualTo(1);
  }

  @Test
  void doesNotSendWhileAnotherWorkerHoldsTheClaim() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    claimedSecondsAgo(20);

    assertThatThrownBy(() -> worker.process(delivery)).isInstanceOf(ClaimHeldException.class);

    subscriber.verify(0, anyRequestedFor(anyUrl()));
    assertThat(status()).isEqualTo("IN_FLIGHT");
  }

  /** The first worker died, so its attempt is listed too, with an unknown result. */
  @Test
  void sendsAgainAfterADeadWorkersClaimExpires() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    claimedSecondsAgo(40);

    worker.process(delivery);

    subscriber.verify(1, anyRequestedFor(anyUrl()));
    assertThat(status()).isEqualTo("SUCCEEDED");
    var attempts = attempts();
    assertThat(attempts.size("/items")).isEqualTo(2);
    assertThat(attempts.string("/items/0/error")).contains("unknown");
    assertThat(attempts.string("/items/1/statusCode")).isEqualTo("200");
  }

  @Test
  void doesNotSendToAPausedEndpoint() {
    api.patch(tenant.key(), "/v1/endpoints/" + endpoint.id(), "{\"status\": \"PAUSED\"}");

    worker.process(delivery);

    assertDeadWithoutSending();
  }

  @Test
  void doesNotSendToADeletedEndpoint() {
    api.delete(tenant.key(), "/v1/endpoints/" + endpoint.id());

    worker.process(delivery);

    assertDeadWithoutSending();
  }

  /** Must not throw: an error here would block every other endpoint in the Kafka partition. */
  @Test
  void recordsAFailureWhenTheSigningSecretCannotBeRead() {
    jdbc.update("UPDATE endpoints SET secret_enc = '\\x0102' WHERE id = ?", endpoint.id());

    worker.process(delivery);

    subscriber.verify(0, anyRequestedFor(anyUrl()));
    assertThat(status()).isEqualTo("RETRY_SCHEDULED");
    assertThat(attempts().string("/items/0/error")).contains("signing secret");
  }

  @Test
  void ignoresADeliveryThatDoesNotExist() {
    worker.process(UUID.randomUUID());

    subscriber.verify(0, anyRequestedFor(anyUrl()));
  }

  @Test
  void filtersTheListByStatus() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    worker.process(delivery);
    UUID waiting = addDelivery("order-2");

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

  private UUID addDelivery(String idempotencyKey) {
    var event =
        api.postEvent(
            tenant.key(), idempotencyKey, "{\"type\": \"order.created\", \"payload\": {}}");
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO deliveries
          (id, tenant_id, event_id, endpoint_id, status, created_at, updated_at)
        VALUES (?, ?, ?, ?, 'PENDING', now(), now())
        """,
        id,
        tenant.id(),
        UUID.fromString(event.string("/id")),
        endpoint.id());
    return id;
  }

  private void claimedSecondsAgo(int seconds) {
    jdbc.update(
        """
        UPDATE deliveries SET status = 'IN_FLIGHT', claimed_at = now() - make_interval(secs => ?)
        WHERE id = ?
        """,
        seconds,
        delivery);
  }

  private String status() {
    return jdbc.queryForObject(
        "SELECT status FROM deliveries WHERE id = ?", String.class, delivery);
  }

  private Api.Response attempts() {
    return api.get(tenant.key(), "/v1/deliveries/" + delivery + "/attempts");
  }
}
