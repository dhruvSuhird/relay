package dev.relay.fanout;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import dev.relay.common.messaging.KafkaTopic;
import dev.relay.common.messaging.Topics;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Subscribers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.BatchListenerFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import tools.jackson.databind.json.JsonMapper;

/** The whole path with the real Kafka listeners running: event topic to HTTP request. */
@ApiTest
class EventToEndpointApiTest {

  @RegisterExtension
  static WireMockExtension subscriber =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  @Autowired FanoutListener listener;
  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired KafkaTemplate<String, String> kafka;

  private Api.Tenant tenant;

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

  /** After a failure, the listener leaves its log IDs to Kafka's error handler. */
  @AfterEach
  void removeLogIds() {
    MDC.clear();
  }

  @BeforeEach
  void createTenant() {
    tenant = api.createTenant();
    subscriber.stubFor(any(anyUrl()).willReturn(ok()));
  }

  @Test
  void oneEventReachesThreeEndpointsSigned() throws Exception {
    var endpoints =
        Map.of(
            "/one", register(tenant, "/one", "order.created"),
            "/two", register(tenant, "/two", "order.created"),
            "/three", register(tenant, "/three", "order.created"));

    var event =
        send(tenant, "{\"total\": 19.90, \"note\": \"\u0928\u092e\u0938\u094d\u0924\u0947\"}");

    awaitRequests(3);
    for (var entry : endpoints.entrySet()) {
      List<LoggedRequest> requests =
          subscriber.findAll(anyRequestedFor(urlEqualTo(entry.getKey())));
      assertThat(requests).hasSize(1);
      LoggedRequest request = requests.getFirst();
      assertThat(request.getHeader("Relay-Event-Id")).isEqualTo(event.string("/id"));
      assertThat(request.getHeader("Content-Type")).isEqualTo("application/json");
      long timestamp = Long.parseLong(request.getHeader("Relay-Timestamp"));
      assertThat(timestamp).isCloseTo(Instant.now().getEpochSecond(), within(30L));
      assertThat(request.getHeader("Relay-Signature"))
          .isEqualTo("v1=" + hmac(entry.getValue().secret(), timestamp, request.getBody()));
      var body = json.readTree(request.getBodyAsString());
      assertThat(body.at("/id").asString()).isEqualTo(event.string("/id"));
      assertThat(body.at("/type").asString()).isEqualTo("order.created");
      assertThat(body.at("/createdAt").asString()).isEqualTo(event.string("/createdAt"));
      assertThat(request.getBodyAsString())
          .contains("19.90")
          .contains("\u0928\u092e\u0938\u094d\u0924\u0947");
    }
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() ->
            assertThat(api.get(tenant.key(), "/v1/deliveries?status=SUCCEEDED").size("/items"))
                .isEqualTo(3));
  }

  @Test
  void skipsEndpointsThatDidNotAskForTheEvent() {
    register(tenant, "/wanted", "order.created");
    register(tenant, "/other-type", "order.paid");
    var paused = register(tenant, "/paused", "order.created");
    api.patch(tenant.key(), "/v1/endpoints/" + paused.id(), "{\"status\": \"PAUSED\"}");
    var deleted = register(tenant, "/deleted", "order.created");
    api.delete(tenant.key(), "/v1/endpoints/" + deleted.id());
    register(api.createTenant(), "/other-tenant", "order.created");

    send(tenant, "{}");

    awaitRequests(1);
    subscriber.verify(1, anyRequestedFor(urlEqualTo("/wanted")));
    // Each other endpoint would have a row by now, since all rows are saved together.
    assertThat(api.get(tenant.key(), "/v1/deliveries").size("/items")).isEqualTo(1);
    subscriber.verify(1, anyRequestedFor(anyUrl()));
  }

  @Test
  void theSameEventReadTwiceIsDeliveredOnce() {
    register(tenant, "/hooks", "order.created");
    var event = send(tenant, "{}");
    awaitRequests(1);

    publish(tenant, UUID.fromString(event.string("/id")));
    // Another event behind it shows when the repeat has been handled: same key, same partition.
    send(tenant, "{}");

    awaitRequests(2);
    assertThat(
            subscriber.findAll(anyRequestedFor(anyUrl())).stream()
                .filter(r -> r.getHeader("Relay-Event-Id").equals(event.string("/id"))))
        .hasSize(1);
  }

  @Test
  void anUnreadableMessageDoesNotBlockTheNextOne() {
    register(tenant, "/hooks", "order.created");
    kafka.send(Topics.EVENTS, tenant.id().toString(), "not json").join();
    kafka.send(Topics.EVENTS, tenant.id().toString(), "{}").join();
    kafka.send(Topics.EVENTS, tenant.id().toString(), "null").join();
    kafka.send(Topics.EVENTS, tenant.id().toString(), null).join();

    send(tenant, "{}");

    awaitRequests(1);
  }

  @Test
  void eventsHandledTogetherOnlyReachTheirOwnSubscribers() {
    var other = api.createTenant();
    register(tenant, "/created", "order.created");
    register(tenant, "/paid", "order.paid");
    register(other, "/other-created", "order.created");
    UUID created = save(tenant, "order.created");
    UUID paid = save(tenant, "order.paid");
    UUID nobody = save(tenant, "order.unknown");
    UUID otherCreated = save(other, "order.created");

    listener.onEvents(
        List.of(
            message(tenant, created, "order.created"),
            message(tenant, paid, "order.paid"),
            message(tenant, nobody, "order.unknown"),
            message(other, otherCreated, "order.created")));

    awaitRequests(3);
    assertThat(receivedAt("/created")).containsExactly(created.toString());
    assertThat(receivedAt("/paid")).containsExactly(paid.toString());
    assertThat(receivedAt("/other-created")).containsExactly(otherCreated.toString());
  }

  /** Kafka then continues with the broken one, so the events before it must be done. */
  @Test
  void aBrokenEventIsNamedAndTheOnesBeforeItAreDelivered() {
    register(tenant, "/hooks", "order.created");
    UUID first = save(tenant, "order.created");
    UUID last = save(tenant, "order.created");
    var broken = message(tenant, UUID.randomUUID(), "order.created");

    assertThatThrownBy(() ->
            listener.onEvents(
                List.of(
                    message(tenant, first, "order.created"),
                    broken,
                    message(tenant, last, "order.created"))))
        .isInstanceOfSatisfying(
            BatchListenerFailedException.class, e -> assertThat(e.getRecord()).isSameAs(broken));

    awaitRequests(1);
    assertThat(receivedAt("/hooks")).containsExactly(first.toString());
  }

  @Test
  void anUnreadableDeliveryMessageDoesNotBlockTheNextOne() {
    var endpoint = register(tenant, "/hooks", "order.created");
    for (String message : Arrays.asList("not json", "{}", "null", null)) {
      kafka.send(Topics.DELIVERIES, endpoint.id().toString(), message).join();
    }

    send(tenant, "{}");

    awaitRequests(1);
  }

  /** Fan-out saved the row but crashed before telling Kafka, and then the endpoint was paused. */
  @Test
  void aWaitingDeliveryIsNotForgottenWhenItsEndpointIsPaused() {
    var endpoint = register(tenant, "/hooks", "order.created");
    api.patch(tenant.key(), "/v1/endpoints/" + endpoint.id(), "{\"status\": \"PAUSED\"}");
    var event =
        api.postEvent(tenant.key(), "order-1", "{\"type\": \"order.created\", \"payload\": {}}");
    UUID eventId = UUID.fromString(event.string("/id"));
    jdbc.update(
        """
        INSERT INTO deliveries
          (id, tenant_id, event_id, endpoint_id, status, created_at, updated_at)
        VALUES (?, ?, ?, ?, 'PENDING', now(), now())
        """,
        UUID.randomUUID(),
        tenant.id(),
        eventId,
        endpoint.id());

    publish(tenant, eventId);

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            assertThat(api.get(tenant.key(), "/v1/deliveries").string("/items/0/status"))
                .isEqualTo("DEAD"));
  }

  private Subscribers.Endpoint register(Api.Tenant owner, String path, String type) {
    return subscribers.register(owner, subscriber.baseUrl() + path, type);
  }

  private Api.Response send(Api.Tenant owner, String payload) {
    var event =
        api.postEvent(
            owner.key(),
            UUID.randomUUID().toString(),
            "{\"type\": \"order.created\", \"payload\": " + payload + "}");
    publish(owner, UUID.fromString(event.string("/id")));
    return event;
  }

  private UUID save(Api.Tenant owner, String type) {
    return UUID.fromString(
        api.postEvent(
                owner.key(),
                UUID.randomUUID().toString(),
                "{\"type\": \"" + type + "\", \"payload\": {}}")
            .string("/id"));
  }

  private static ConsumerRecord<String, String> message(
      Api.Tenant owner, UUID eventId, String type) {
    String value =
        """
        {"eventId": "%s", "tenantId": "%s", "type": "%s", "createdAt": "2026-01-01T00:00:00Z"}
        """
            .formatted(eventId, owner.id(), type);
    return new ConsumerRecord<>(Topics.EVENTS, 0, 0, owner.id().toString(), value);
  }

  private static List<String> receivedAt(String path) {
    return subscriber.findAll(anyRequestedFor(urlEqualTo(path))).stream()
        .map(request -> request.getHeader("Relay-Event-Id"))
        .toList();
  }

  /** Stands in for the outbox relay, which has its own tests. */
  private void publish(Api.Tenant owner, UUID eventId) {
    String message =
        """
        {"eventId": "%s", "tenantId": "%s", "type": "order.created", "createdAt": "2026-01-01T00:00:00Z"}
        """
            .formatted(eventId, owner.id());
    kafka.send(Topics.EVENTS, owner.id().toString(), message).join();
  }

  private void awaitRequests(int count) {
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> subscriber.verify(count, anyRequestedFor(anyUrl())));
  }

  /** Written separately from Relay's own signer, the way a subscriber would. */
  private static String hmac(String secret, long timestamp, byte[] body) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(mac.doFinal(body));
  }
}
