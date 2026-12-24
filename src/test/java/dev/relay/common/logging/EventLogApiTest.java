package dev.relay.common.logging;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import dev.relay.common.messaging.KafkaTopic;
import dev.relay.common.messaging.Topics;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.CapturedLogs;
import dev.relay.support.Subscribers;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;

/** Whoever searches the logs for an event ID must find everything that happened to the event. */
@ApiTest
class EventLogApiTest {

  @RegisterExtension
  static WireMockExtension subscriber =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  @RegisterExtension CapturedLogs logs = new CapturedLogs();

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired KafkaTemplate<String, String> kafka;

  private Api.Tenant tenant;
  private Subscribers.Endpoint endpoint;

  @BeforeAll
  static void startListeners(
      @Autowired KafkaListenerEndpointRegistry listeners, @Autowired List<KafkaTopic> topics) {
    topics.forEach(KafkaTopic::recheck);
    listeners.getListenerContainers().forEach(MessageListenerContainer::start);
  }

  @AfterAll
  static void stopListeners(@Autowired KafkaListenerEndpointRegistry listeners) {
    listeners.getListenerContainers().forEach(MessageListenerContainer::stop);
  }

  @BeforeEach
  void createEndpoint() {
    tenant = api.createTenant();
    endpoint =
        subscribers.register(tenant, subscriber.baseUrl() + "/hooks?token=hidden", "order.created");
  }

  @Test
  void theEventIdConnectsTheRequestWithTheDelivery() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));

    var response = sendEvent();
    UUID eventId = UUID.fromString(response.string("/id"));

    await().atMost(Duration.ofSeconds(20)).until(() -> logs.about(eventId).size() >= 2);
    var lines = logs.about(eventId);
    assertThat(lines)
        .hasSize(2)
        .allSatisfy(
            line -> assertThat(line.ids()).containsEntry("tenantId", tenant.id().toString()));
    assertThat(lines.getFirst().text()).contains("accepted");
    assertThat(lines.getFirst().ids())
        .containsEntry("requestId", response.raw().getHeader("Relay-Request-Id"));
    assertThat(lines.getLast().text()).contains("200").contains("Attempt 1");
    assertThat(lines.getLast().ids())
        .containsEntry("endpointId", endpoint.id().toString())
        .containsKey("deliveryId")
        .doesNotContainKey("requestId");
  }

  @Test
  void aFailedAttemptSaysWhyAndWhatHappensNext() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(503)));

    UUID eventId = UUID.fromString(sendEvent().string("/id"));

    await().atMost(Duration.ofSeconds(20)).until(() -> logs.about(eventId).size() >= 2);
    assertThat(logs.about(eventId).getLast().text()).contains("503").contains("RETRY_SCHEDULED");
  }

  @Test
  void neitherPayloadsNorUrlsNorSecretsAreLogged() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(503)));

    UUID eventId = UUID.fromString(sendEvent().string("/id"));

    await().atMost(Duration.ofSeconds(20)).until(() -> logs.about(eventId).size() >= 2);
    assertThat(logs.lines())
        .extracting(line -> line.text() + line.ids())
        .noneMatch(line ->
            line.contains("hidden")
                || line.contains("private-value")
                || line.contains(tenant.key())
                || line.contains(endpoint.secret()));
  }

  /** The same threads handle one message after another. */
  @Test
  void idsDoNotLeakIntoTheNextMessage() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));
    UUID eventId = UUID.fromString(sendEvent().string("/id"));
    await().atMost(Duration.ofSeconds(20)).until(() -> logs.about(eventId).size() >= 2);

    for (int i = 0; i < 6; i++) {
      kafka.send(Topics.EVENTS, i % 3, tenant.id().toString(), "not json").join();
      kafka.send(Topics.DELIVERIES, i, endpoint.id().toString(), "not json").join();
    }

    await()
        .atMost(Duration.ofSeconds(20))
        .until(() ->
            logs.lines().stream().filter(l -> l.text().startsWith("Skipping a message")).count()
                >= 12);
    assertThat(logs.about(eventId)).hasSize(2);
  }

  /** The error handler needs the IDs of a failed event, so nothing removes them right away. */
  @Test
  void idsOfAFailedEventDoNotLeakIntoTheNextOne() {
    UUID failed = UUID.randomUUID();
    String unknownEvent =
        """
        {"eventId": "%s", "tenantId": "%s", "type": "order.created", "createdAt": "2026-01-01T00:00:00Z"}
        """
            .formatted(failed, tenant.id());
    kafka.send(Topics.EVENTS, 0, "key", unknownEvent).join();
    await().atMost(Duration.ofSeconds(20)).until(() -> skipped().count() == 1);

    kafka.send(Topics.EVENTS, 0, "key", "not json").join();
    await().atMost(Duration.ofSeconds(20)).until(() -> skipped().count() == 2);

    assertThat(skipped().toList().getFirst().ids()).containsEntry("eventId", failed.toString());
    assertThat(skipped().toList().getLast().ids()).doesNotContainKeys("eventId", "tenantId");
  }

  private Stream<CapturedLogs.Line> skipped() {
    return logs.lines().stream().filter(line -> line.text().startsWith("Skipping a message"));
  }

  /** This line is written after the listener has already failed. */
  @Test
  void aMessageThatCannotBeHandledIsLoggedWithItsEventId() {
    UUID eventId = UUID.randomUUID();
    String unknownEvent =
        """
        {"eventId": "%s", "tenantId": "%s", "type": "order.created", "createdAt": "2026-01-01T00:00:00Z"}
        """
            .formatted(eventId, tenant.id());

    kafka.send(Topics.EVENTS, tenant.id().toString(), unknownEvent).join();

    await()
        .atMost(Duration.ofSeconds(20))
        .until(() ->
            logs.about(eventId).stream()
                .anyMatch(line -> line.text().startsWith("Skipping a message")));
  }

  private Api.Response sendEvent() {
    var response =
        api.postEvent(
            tenant.key(),
            UUID.randomUUID().toString(),
            "{\"type\": \"order.created\", \"payload\": {\"card\": \"private-value\"}}");
    String message =
        """
        {"eventId": "%s", "tenantId": "%s", "type": "order.created", "createdAt": "2026-01-01T00:00:00Z"}
        """
            .formatted(response.string("/id"), tenant.id());
    kafka.send(Topics.EVENTS, tenant.id().toString(), message).join();
    return response;
  }
}
