package dev.relay.delivery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import dev.relay.common.messaging.Topics;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Deliveries;
import dev.relay.support.Messages;
import dev.relay.support.Subscribers;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;

/** Failing, waiting, giving up and replaying, one step at a time. */
@ApiTest
class ReplayApiTest {

  @RegisterExtension
  static WireMockExtension subscriber =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired Deliveries deliveries;
  @Autowired Messages messages;
  @Autowired RetryScheduler scheduler;
  @Autowired DeliveryWorker worker;

  private Api.Tenant tenant;
  private Subscribers.Endpoint endpoint;
  private UUID delivery;

  @BeforeEach
  void createDelivery() {
    tenant = api.createTenant();
    endpoint = subscribers.register(tenant, subscriber.baseUrl() + "/hooks", "order.created");
    delivery = deliveries.add(tenant, endpoint);
  }

  @Test
  void aFailedDeliverySucceedsOnItsRetryWithTheSameEventId() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500)));
    process();
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));

    // The message for the first attempt arrives again: it is too early for the second one.
    process();
    assertThat(deliveries.attempts(delivery)).isEqualTo(1);
    deliveries.scheduleRetry(delivery, Duration.ofSeconds(-1));
    scheduler.queueDueRetries();
    process();

    assertThat(deliveries.status(delivery)).isEqualTo("SUCCEEDED");
    assertThat(deliveries.attempts(delivery)).isEqualTo(2);
    assertThat(subscriber.getAllServeEvents())
        .extracting(e -> e.getRequest().getHeader("Relay-Event-Id"))
        .containsExactly(delivery.toString(), delivery.toString());
  }

  @Test
  void aReplaySendsADeadDeliveryAgain() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    deliveries.kill(delivery);

    var response = replay();

    assertThat(response.status()).as(response.text()).isEqualTo(202);
    assertThat(response.string("/id")).isEqualTo(delivery.toString());
    assertThat(response.string("/status")).isEqualTo("RETRY_SCHEDULED");
    scheduler.queueDueRetries();
    process();
    assertThat(deliveries.status(delivery)).isEqualTo("SUCCEEDED");
    assertThat(deliveries.attempts(delivery)).isEqualTo(11);
  }

  @Test
  void aReplayGetsTenNewAttemptsAndIsReportedAgainWhenTheyFail() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500)));
    deliveries.setAttempts(delivery, 9);
    process();
    scheduler.sendDeadLetters();

    replay();
    scheduler.queueDueRetries();
    process();
    assertThat(deliveries.status(delivery)).isEqualTo("RETRY_SCHEDULED");

    deliveries.setAttempts(delivery, 19);
    deliveries.scheduleRetry(delivery, Duration.ofSeconds(-1));
    scheduler.queueDueRetries();
    process();
    assertThat(deliveries.status(delivery)).isEqualTo("DEAD");

    scheduler.sendDeadLetters();
    assertThat(messages.withKey(Topics.DEAD_LETTER, endpoint.id())).hasSize(2);
    var log = api.get(tenant.key(), "/v1/deliveries/" + delivery + "/attempts");
    assertThat(log.body().at("/items").findValuesAsString("attemptNumber"))
        .containsExactly("10", "11", "20");
  }

  @Test
  void onlyDeadDeliveriesCanBeReplayed() {
    assertThat(replay().status()).isEqualTo(409);

    deliveries.scheduleRetry(delivery, Duration.ofSeconds(60));
    assertThat(replay().status()).isEqualTo(409);

    assertThat(deliveries.status(delivery)).isEqualTo("RETRY_SCHEDULED");
  }

  @Test
  void refusesToReplayToAnEndpointThatIsPausedOrDeleted() {
    deliveries.kill(delivery);

    api.patch(tenant.key(), "/v1/endpoints/" + endpoint.id(), "{\"status\": \"PAUSED\"}");
    var paused = replay();
    api.delete(tenant.key(), "/v1/endpoints/" + endpoint.id());
    var deleted = replay();

    assertThat(paused.status()).isEqualTo(409);
    assertThat(paused.string("/detail")).contains("paused or deleted");
    assertThat(deleted.status()).isEqualTo(409);
    assertThat(deliveries.status(delivery)).isEqualTo("DEAD");
  }

  @Test
  void anotherTenantCannotReplayIt() {
    deliveries.kill(delivery);
    var other = api.createTenant();

    assertThat(api.post(other.key(), "/v1/deliveries/" + delivery + "/replay", null).status())
        .isEqualTo(404);
    assertThat(api.post(tenant.key(), "/v1/deliveries/" + UUID.randomUUID() + "/replay", null))
        .extracting(Api.Response::status)
        .isEqualTo(404);

    assertThat(deliveries.status(delivery)).isEqualTo("DEAD");
  }

  @Test
  void twoReplaysAtOnceStartOnlyOne() throws Exception {
    deliveries.kill(delivery);
    var barrier = new CyclicBarrier(2);
    Callable<Integer> call =
        () -> {
          barrier.await();
          return replay().status();
        };

    try (var pool = Executors.newFixedThreadPool(2)) {
      var results = pool.invokeAll(List.of(call, call));
      assertThat(List.of(results.get(0).get(), results.get(1).get()))
          .containsExactlyInAnyOrder(202, 409);
    }
  }

  private void process() {
    worker
        .prepare(new DeliveryMessage(delivery, tenant.id(), delivery, endpoint.id()))
        .ifPresent(Runnable::run);
  }

  private Api.Response replay() {
    return api.post(tenant.key(), "/v1/deliveries/" + delivery + "/replay", null);
  }
}
