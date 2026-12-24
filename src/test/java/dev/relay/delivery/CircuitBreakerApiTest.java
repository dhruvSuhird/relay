package dev.relay.delivery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import dev.relay.endpoint.EndpointDirectory;
import dev.relay.endpoint.EndpointDirectory.EventType;
import dev.relay.ratelimit.RateLimiter;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Deliveries;
import dev.relay.support.RateLimits;
import dev.relay.support.Subscribers;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;

@ApiTest
class CircuitBreakerApiTest {

  @RegisterExtension
  static WireMockExtension subscriber =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired Deliveries deliveries;
  @Autowired DeliveryWorker worker;
  @Autowired DeliveryProperties properties;
  @Autowired EndpointDirectory endpoints;
  @Autowired RateLimiter limiter;
  @Autowired RateLimits limits;

  private Api.Tenant tenant;
  private Subscribers.Endpoint endpoint;

  @BeforeEach
  void createFailingEndpoint() {
    tenant = api.createTenant();
    endpoint = subscribers.register(tenant, subscriber.baseUrl() + "/hooks", "order.created");
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500)));
    for (int i = 0; i < 5; i++) {
      process(deliveries.add(tenant, endpoint));
    }
  }

  @Test
  void anEndpointThatKeepsFailingGetsNoMoreRequests() {
    assertThat(endpointStatus()).isEqualTo("FAILING");
    UUID next = deliveries.add(tenant, endpoint);

    process(next);

    subscriber.verify(5, anyRequestedFor(anyUrl()));
    assertThat(deliveries.status(next)).isEqualTo("RETRY_SCHEDULED");
    var attempts = api.get(tenant.key(), "/v1/deliveries/" + next + "/attempts");
    assertThat(attempts.size("/items")).isEqualTo(1);
    assertThat(attempts.string("/items/0/error")).startsWith("Not sent");
  }

  /** Otherwise deliveries to an endpoint that is gone for good would never end. */
  @Test
  void skippedDeliveriesEndToo() {
    UUID last = deliveries.add(tenant, endpoint);
    deliveries.setAttempts(last, 9);

    process(last);

    assertThat(deliveries.status(last)).isEqualTo("DEAD");
  }

  @Test
  void oneTestRequestFindsOutThatTheEndpointWorksAgain() throws Exception {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    UUID test = deliveries.add(tenant, endpoint);
    UUID meanwhile = deliveries.add(tenant, endpoint);
    waitUntilHalfOpen();

    Runnable sending = worker.prepare(message(test)).orElseThrow();
    process(meanwhile);
    assertThat(deliveries.status(meanwhile)).isEqualTo("RETRY_SCHEDULED");
    assertThat(deliveries.attempts(meanwhile)).as("no attempt used").isZero();
    sending.run();

    assertThat(deliveries.status(test)).isEqualTo("SUCCEEDED");
    assertThat(endpointStatus()).isEqualTo("ACTIVE");
    UUID next = deliveries.add(tenant, endpoint);
    process(next);
    assertThat(deliveries.status(next)).isEqualTo("SUCCEEDED");
  }

  /** If the test request was lost here, the endpoint would stay blocked until a restart. */
  @Test
  void aTestThatCannotBeSentDoesNotBlockTheEndpoint() throws Exception {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    UUID refused = deliveries.add(tenant, endpoint);
    waitUntilHalfOpen();
    limiter.allowDelivery(tenant.id());
    limits.blockDeliveries(tenant);
    process(refused);
    assertThat(deliveries.attempts(refused)).isZero();
    process(UUID.randomUUID());
    Thread.sleep(400);

    UUID next = deliveries.add(tenant, endpoint);
    process(next);

    assertThat(deliveries.status(next)).isEqualTo("SUCCEEDED");
  }

  @Test
  void aFailingEndpointStillGetsEventsAndReplays() {
    var event = new EventType(tenant.id(), "order.created");
    assertThat(endpoints.findSubscribers(Set.of(event)).get(event)).containsExactly(endpoint.id());
    UUID dead = deliveries.add(tenant, endpoint);
    deliveries.kill(dead);

    assertThat(api.post(tenant.key(), "/v1/deliveries/" + dead + "/replay", null).status())
        .isEqualTo(202);
  }

  @Test
  void aPauseByTheTenantIsNeverOverwritten() {
    api.patch(tenant.key(), "/v1/endpoints/" + endpoint.id(), "{\"status\": \"PAUSED\"}");

    endpoints.markFailing(endpoint.id());
    endpoints.markRecovered(endpoint.id());

    assertThat(endpointStatus()).isEqualTo("PAUSED");
  }

  private void waitUntilHalfOpen() throws InterruptedException {
    Duration wait = properties.breaker().openFor().plusMillis(100);
    Thread.sleep(wait);
  }

  private String endpointStatus() {
    return api.get(tenant.key(), "/v1/endpoints/" + endpoint.id()).string("/status");
  }

  private void process(UUID id) {
    worker.prepare(message(id)).ifPresent(Runnable::run);
  }

  private DeliveryMessage message(UUID id) {
    return new DeliveryMessage(id, tenant.id(), id, endpoint.id());
  }
}
