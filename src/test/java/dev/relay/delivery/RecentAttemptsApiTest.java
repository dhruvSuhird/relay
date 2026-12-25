package dev.relay.delivery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import dev.relay.delivery.RecentAttempts.Attempt;
import dev.relay.endpoint.EndpointDirectory;
import dev.relay.ingest.EventReader;
import dev.relay.ratelimit.RateLimiter;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Deliveries;
import dev.relay.support.Subscribers;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/** What other modules learn about attempts. */
@ApiTest
class RecentAttemptsApiTest {

  @RegisterExtension
  static WireMockExtension subscriber =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired Deliveries deliveries;
  @Autowired JdbcTemplate jdbc;
  @Autowired RecentAttempts attempts;
  @Autowired RetryScheduler scheduler;
  @Autowired DeliveryStore store;
  @Autowired EndpointDirectory endpoints;
  @Autowired EventReader events;
  @Autowired WebhookSender sender;
  @Autowired RateLimiter limiter;
  @Autowired EndpointBreakers breakers;
  @Autowired DeliveryMetrics metrics;
  @Autowired JsonMapper json;
  @Autowired Clock clock;

  private final List<Object> published = new ArrayList<>();
  private Api.Tenant tenant;
  private Subscribers.Endpoint endpoint;

  @BeforeEach
  void createEndpoint() {
    tenant = api.createTenant();
    endpoint = subscribers.register(tenant, subscriber.baseUrl() + "/hooks", "order.created");
  }

  @Test
  void listsTheNewestAttemptsOfOneEndpointFirst() {
    var other = subscribers.register(tenant, subscriber.baseUrl() + "/other", "order.created");
    answer(200);
    process(endpoint);
    answer(503);
    process(endpoint);
    process(other);
    subscriber.stubFor(any(anyUrl()).willReturn(ok().withFixedDelay(1500)));
    process(endpoint);

    List<Attempt> found = attempts.latest(endpoint.id(), 10);

    assertThat(found)
        .extracting(Attempt::failure)
        .containsExactly(FailureKind.TIMED_OUT, FailureKind.BAD_STATUS, null);
    assertThat(found).extracting(Attempt::statusCode).containsExactly(null, 503, 200);
    assertThat(found.getFirst().responseMs()).isBetween(900L, 1400L);
    assertThat(Duration.between(found.getFirst().at(), Instant.now())).isLessThan(ofSeconds(30));
    assertThat(attempts.latest(endpoint.id(), 1)).containsExactly(found.getFirst());
  }

  /** They say nothing about the endpoint. */
  @Test
  void leavesOutAttemptsThatNeverReachedTheEndpoint() {
    answer(500);
    for (int i = 0; i < 7; i++) {
      process(endpoint);
    }
    UUID lost = deliveries.add(tenant, endpoint);
    deliveries.claim(lost, ofSeconds(40));
    scheduler.recoverLostDeliveries();
    assertThat(deliveries.attempts(lost)).isEqualTo(1);

    assertThat(attempts.latest(endpoint.id(), 20))
        .as("the breaker let 5 through, skipped 2, and one worker died")
        .hasSize(5)
        .allMatch(attempt -> attempt.failure() == FailureKind.BAD_STATUS);
  }

  @Test
  void anUnreadableSecretIsNotTheEndpointsFault() {
    jdbc.update("UPDATE endpoints SET secret_enc = ? WHERE id = ?", new byte[40], endpoint.id());

    process(endpoint);

    assertThat(attempts.latest(endpoint.id(), 20)).isEmpty();
    assertThat(published).isEmpty();
  }

  @Test
  void knowsWhetherTheEndpointHasWorkedSince() {
    answer(200);
    process(endpoint);
    Instant afterwards = clock.instant();
    answer(500);
    process(endpoint);

    assertThat(attempts.workedSince(endpoint.id(), afterwards.minusSeconds(30))).isTrue();
    assertThat(attempts.workedSince(endpoint.id(), afterwards)).isFalse();
  }

  @Test
  void announcesOnlyFailuresOfTheEndpoint() {
    answer(200);
    process(endpoint);
    assertThat(published).isEmpty();
    answer(500);
    // 80% of the first 5 attempts have failed after 4, so the last one is skipped.
    for (int i = 0; i < 5; i++) {
      process(endpoint);
    }

    assertThat(published).hasSize(4).containsOnly(new AttemptFailed(tenant.id(), endpoint.id()));
  }

  /** Whoever listens is an extra. The delivery comes first. */
  @Test
  void aListenerThatFailsDoesNotHarmTheDelivery() {
    answer(500);
    var worker =
        worker(event -> {
          throw new IllegalStateException("listener failed");
        });

    for (int i = 0; i < 5; i++) {
      UUID id = deliveries.add(tenant, endpoint);
      worker.prepare(message(id, endpoint)).ifPresent(Runnable::run);
      assertThat(deliveries.status(id)).isEqualTo("RETRY_SCHEDULED");
    }

    assertThat(api.get(tenant.key(), "/v1/endpoints/" + endpoint.id()).string("/status"))
        .isEqualTo("FAILING");
  }

  private static Duration ofSeconds(int seconds) {
    return Duration.ofSeconds(seconds);
  }

  private void answer(int status) {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(status)));
  }

  private void process(Subscribers.Endpoint to) {
    UUID id = deliveries.add(tenant, to);
    worker(published::add).prepare(message(id, to)).ifPresent(Runnable::run);
  }

  private DeliveryWorker worker(ApplicationEventPublisher publisher) {
    return new DeliveryWorker(
        store, endpoints, events, sender, limiter, breakers, metrics, publisher, json, clock);
  }

  private DeliveryMessage message(UUID id, Subscribers.Endpoint to) {
    return new DeliveryMessage(id, tenant.id(), id, to.id());
  }
}
