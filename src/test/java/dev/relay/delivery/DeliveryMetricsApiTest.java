package dev.relay.delivery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import dev.relay.ratelimit.RateLimiter;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Deliveries;
import dev.relay.support.Metrics;
import dev.relay.support.RateLimits;
import dev.relay.support.Subscribers;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@ApiTest
class DeliveryMetricsApiTest {

  @RegisterExtension
  static WireMockExtension subscriber =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired Deliveries deliveries;
  @Autowired Metrics metrics;
  @Autowired DeliveryWorker worker;
  @Autowired RetryScheduler scheduler;
  @Autowired RetryBacklog backlog;
  @Autowired RateLimiter limiter;
  @Autowired RateLimits limits;
  @Autowired DeliveryProperties properties;
  @Autowired JdbcTemplate jdbc;

  private Api.Tenant tenant;
  private Subscribers.Endpoint endpoint;

  @BeforeEach
  void createEndpoint() {
    tenant = api.createTenant();
    endpoint = subscribers.register(tenant, subscriber.baseUrl() + "/hooks", "order.created");
  }

  @Test
  void countsAttemptsByOutcome() {
    double succeeded = attempts("succeeded");
    double failed = attempts("failed");
    double skipped = attempts("skipped");

    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    process(deliveries.add(tenant, endpoint));
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500)));
    // The success counts too, so the breaker opens after 4 failures: 80% of 5.
    for (int i = 0; i < 6; i++) {
      process(deliveries.add(tenant, endpoint));
    }

    assertThat(attempts("succeeded") - succeeded).isEqualTo(1);
    assertThat(attempts("failed") - failed).isEqualTo(4);
    assertThat(attempts("skipped") - skipped).isEqualTo(2);
  }

  @Test
  void measuresHowLongTheSubscriberTakes() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok().withFixedDelay(200)));
    var timer = metrics.timer("relay.subscriber.response");
    long count = timer.count();
    double total = timer.totalTime(TimeUnit.MILLISECONDS);

    process(deliveries.add(tenant, endpoint));

    assertThat(timer.count() - count).isEqualTo(1);
    assertThat(timer.totalTime(TimeUnit.MILLISECONDS) - total).isBetween(200.0, 900.0);
  }

  @Test
  void measuresTheTimeFromTheEventToItsDelivery() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    UUID delivery = deliveries.add(tenant, endpoint);
    jdbc.update(
        "UPDATE events SET created_at = now() - interval '60 seconds' WHERE id = ?", delivery);
    var timer = metrics.timer("relay.delivery.time");
    long count = timer.count();
    double total = timer.totalTime(TimeUnit.SECONDS);

    process(delivery);

    assertThat(timer.count() - count).isEqualTo(1);
    assertThat(timer.totalTime(TimeUnit.SECONDS) - total).isBetween(59.0, 70.0);
  }

  /** The time until someone replays a delivery says nothing about how fast Relay is. */
  @Test
  void aReplayDoesNotCountAsASlowDelivery() {
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    UUID delivery = deliveries.add(tenant, endpoint);
    deliveries.kill(delivery);
    api.post(tenant.key(), "/v1/deliveries/" + delivery + "/replay", null);
    jdbc.update(
        "UPDATE deliveries SET status = 'PENDING', next_retry_at = NULL WHERE id = ?", delivery);
    long count = metrics.timer("relay.delivery.time").count();

    process(delivery);

    assertThat(deliveries.status(delivery)).isEqualTo("SUCCEEDED");
    assertThat(metrics.timer("relay.delivery.time").count()).isEqualTo(count);
  }

  @Test
  void countsWhyADeliveryWasPutBack() throws Exception {
    double breakerTest = postponed("breaker_test");
    double rate = postponed("rate");
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(500)));
    for (int i = 0; i < 5; i++) {
      process(deliveries.add(tenant, endpoint));
    }
    Thread.sleep(properties.breaker().openFor().plusMillis(100));

    var test = worker.prepare(message(deliveries.add(tenant, endpoint))).orElseThrow();
    process(deliveries.add(tenant, endpoint));
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
    test.run();
    limiter.allowDelivery(tenant.id());
    limits.blockDeliveries(tenant);
    process(deliveries.add(tenant, endpoint));

    assertThat(postponed("breaker_test") - breakerTest).isEqualTo(1);
    assertThat(postponed("rate") - rate).isEqualTo(1);
  }

  @Test
  void countsADeadDeliveryOnce() {
    scheduler.sendDeadLetters();
    double dead = metrics.count("relay.deliveries.dead");
    deliveries.kill(deliveries.add(tenant, endpoint));

    scheduler.sendDeadLetters();
    scheduler.sendDeadLetters();

    assertThat(metrics.count("relay.deliveries.dead") - dead).isEqualTo(1);
  }

  @Test
  void countsAnAttemptWhoseWorkerDied() {
    scheduler.recoverLostDeliveries();
    double lost = attempts("lost");
    deliveries.claim(deliveries.add(tenant, endpoint), Duration.ofSeconds(40));

    scheduler.recoverLostDeliveries();

    assertThat(attempts("lost") - lost).isEqualTo(1);
  }

  @Test
  void showsHowManyRetriesAreDue() {
    scheduler.queueDueRetries();
    backlog.measure();
    double before = metrics.gauge("relay.retries.due");
    deliveries.scheduleRetry(deliveries.add(tenant, endpoint), Duration.ofSeconds(-5));
    deliveries.scheduleRetry(deliveries.add(tenant, endpoint), Duration.ofSeconds(60));

    backlog.measure();

    assertThat(metrics.gauge("relay.retries.due") - before).isEqualTo(1);
  }

  private double attempts(String outcome) {
    return metrics.count("relay.delivery.attempts", "outcome", outcome);
  }

  private double postponed(String reason) {
    return metrics.count("relay.deliveries.postponed", "reason", reason);
  }

  private void process(UUID id) {
    worker.prepare(message(id)).ifPresent(Runnable::run);
  }

  private DeliveryMessage message(UUID id) {
    return new DeliveryMessage(id, tenant.id(), id, endpoint.id());
  }
}
