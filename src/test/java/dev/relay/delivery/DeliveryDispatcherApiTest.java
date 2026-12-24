package dev.relay.delivery;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import dev.relay.ratelimit.RateLimiter;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Deliveries;
import dev.relay.support.Metrics;
import dev.relay.support.RateLimits;
import dev.relay.support.Subscribers;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** What the Kafka listener does with each message: send it now, or put it back. */
@ApiTest
class DeliveryDispatcherApiTest {

  private static final int SLOTS = 10;

  @RegisterExtension
  static WireMockExtension subscriber =
      WireMockExtension.newInstance()
          .options(wireMockConfig().dynamicPort().containerThreads(60))
          .build();

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired Deliveries deliveries;
  @Autowired Metrics metrics;
  @Autowired JdbcTemplate jdbc;
  @Autowired DeliveryDispatcher dispatcher;
  @Autowired RateLimiter limiter;
  @Autowired RateLimits limits;

  private Api.Tenant noisy;
  private Subscribers.Endpoint slow;

  @BeforeEach
  void createNoisyTenant() {
    noisy = api.createTenant();
    slow = subscribers.register(noisy, subscriber.baseUrl() + "/slow", "order.created");
    subscriber.stubFor(any(urlEqualTo("/slow")).willReturn(ok().withFixedDelay(700)));
    subscriber.stubFor(any(urlEqualTo("/fast")).willReturn(ok()));
  }

  @Test
  void doesNotWaitForASlowSubscriber() {
    List<UUID> ids = deliveries.add(noisy, slow, SLOTS);

    long start = System.nanoTime();
    ids.forEach(id -> dispatch(noisy, slow, id));

    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(600));
    awaitStatus(ids, "SUCCEEDED");
  }

  @Test
  void aTenantWithoutAFreeSlotWaitsWithoutLosingAnAttempt() {
    double putBack = metrics.count("relay.deliveries.postponed", "reason", "slots");
    List<UUID> sending = deliveries.add(noisy, slow, SLOTS);
    UUID tooMany = deliveries.add(noisy, slow);
    var quiet = api.createTenant();
    var fast = subscribers.register(quiet, subscriber.baseUrl() + "/fast", "order.created");
    UUID other = deliveries.add(quiet, fast);

    sending.forEach(id -> dispatch(noisy, slow, id));
    dispatch(noisy, slow, tooMany);
    dispatch(quiet, fast, other);

    assertThat(deliveries.status(tooMany)).isEqualTo("RETRY_SCHEDULED");
    assertThat(metrics.count("relay.deliveries.postponed", "reason", "slots") - putBack)
        .isEqualTo(1);
    assertThat(deliveries.attempts(tooMany)).isZero();
    assertThat(secondsUntilRetry(tooMany)).isBetween(0.0, 1.0);
    awaitStatus(List.of(other), "SUCCEEDED");
    awaitStatus(sending, "SUCCEEDED");
    subscriber.verify(SLOTS, anyRequestedFor(urlEqualTo("/slow")));
  }

  @Test
  void aTenantOverItsRateWaitsWithoutLosingAnAttempt() {
    UUID delivery = deliveries.add(noisy, slow);
    emptyBucket(noisy);

    dispatch(noisy, slow, delivery);

    assertThat(deliveries.status(delivery)).isEqualTo("RETRY_SCHEDULED");
    assertThat(deliveries.attempts(delivery)).isZero();
    subscriber.verify(0, anyRequestedFor(anyUrl()));
  }

  /** A delivery that wasn't sent must give its slot back, or the tenant would soon have none. */
  @Test
  void slotsAreGivenBackWhenNothingIsSent() {
    for (int i = 0; i < 2 * SLOTS; i++) {
      dispatch(noisy, slow, UUID.randomUUID());
    }
    UUID delivery = deliveries.add(noisy, slow);

    dispatch(noisy, slow, delivery);

    awaitStatus(List.of(delivery), "SUCCEEDED");
  }

  @Test
  void aMessageThatArrivesTwiceIsSentOnce() {
    UUID delivery = deliveries.add(noisy, slow);

    dispatch(noisy, slow, delivery);
    dispatch(noisy, slow, delivery);

    awaitStatus(List.of(delivery), "SUCCEEDED");
    subscriber.verify(1, anyRequestedFor(anyUrl()));
  }

  private void dispatch(Api.Tenant tenant, Subscribers.Endpoint endpoint, UUID delivery) {
    dispatcher.dispatch(new DeliveryMessage(delivery, tenant.id(), delivery, endpoint.id()));
  }

  private void emptyBucket(Api.Tenant tenant) {
    assertThat(limiter.allowDelivery(tenant.id())).isTrue();
    limits.blockDeliveries(tenant);
    assertThat(limiter.allowDelivery(tenant.id())).isFalse();
  }

  private void awaitStatus(List<UUID> ids, String status) {
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> assertThat(ids).allMatch(id -> deliveries.status(id).equals(status)));
  }

  private double secondsUntilRetry(UUID id) {
    return jdbc.queryForObject(
        "SELECT extract(epoch FROM next_retry_at - now()) FROM deliveries WHERE id = ?",
        Double.class,
        id);
  }
}
