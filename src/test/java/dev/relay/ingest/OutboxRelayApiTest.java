package dev.relay.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.relay.common.messaging.KafkaTopic;
import dev.relay.common.messaging.Topics;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

@ApiTest
class OutboxRelayApiTest {

  private static final String ORDER =
      """
      {"type": "order.created", "payload": {"orderId": 42}}
      """;

  @Autowired Api api;
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired OutboxRelay relay;
  @Autowired OutboxPublisher publisher;
  @Autowired ConsumerFactory<String, String> consumers;
  @Autowired KafkaContainer kafka;
  @Autowired PlatformTransactionManager transactions;
  @Autowired KafkaAdmin kafkaAdmin;
  @Autowired KafkaTopic eventsTopic;
  @Autowired OutboxRepository outbox;
  @Autowired Clock clock;

  private Api.Tenant tenant;

  @BeforeEach
  void createTenant() {
    // Clear what other tests left behind, so each test starts with an empty outbox.
    relay.drain();
    tenant = api.createTenant();
  }

  @Test
  void publishesTheEventWithoutItsPayload() {
    var accepted = api.postEvent(tenant.key(), "order-42", ORDER);

    relay.drain();

    var messages = messagesFor(tenant);
    assertThat(messages).hasSize(1);
    var body = json.readTree(messages.getFirst().value());
    assertThat(body.at("/eventId").asString()).isEqualTo(accepted.string("/id"));
    assertThat(body.at("/tenantId").asString()).isEqualTo(tenant.id().toString());
    assertThat(body.at("/type").asString()).isEqualTo("order.created");
    assertThat(body.at("/createdAt").asString()).isEqualTo(accepted.string("/createdAt"));
    assertThat(messages.getFirst().value()).doesNotContain("orderId");
    assertThat(unpublished(tenant)).isZero();
  }

  @Test
  void doesNotPublishTheSameEventAgain() {
    api.postEvent(tenant.key(), "order-42", ORDER);

    relay.drain();
    relay.drain();

    assertThat(messagesFor(tenant)).hasSize(1);
  }

  @Test
  void publishesABacklogOfSeveralBatchesInOrder() {
    List<String> sent = addEvents(250);

    relay.drain();

    assertThat(eventIds(messagesFor(tenant))).isEqualTo(sent);
    assertThat(unpublished(tenant)).isZero();
  }

  @Test
  void twoRelaysAtOncePublishEachEventOnce() throws Exception {
    List<String> sent = addEvents(300);
    var barrier = new CyclicBarrier(2);
    Callable<Void> drain =
        () -> {
          barrier.await();
          relay.drain();
          return null;
        };

    try (var pool = Executors.newFixedThreadPool(2)) {
      for (var result : pool.invokeAll(List.of(drain, drain))) {
        result.get();
      }
    }
    relay.drain();

    assertThat(eventIds(messagesFor(tenant))).isEqualTo(sent);
  }

  /** The app dies after Kafka confirms but before Postgres commits: sent twice, never lost. */
  @Test
  void sendsAgainWhenTheConfirmationWasNotSaved() {
    api.postEvent(tenant.key(), "order-42", ORDER);

    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> {
          assertThat(publisher.publishBatch(Set.of()).published()).isEqualTo(1);
          status.setRollbackOnly();
        });
    assertThat(unpublished(tenant)).isEqualTo(1);
    relay.drain();

    assertThat(eventIds(messagesFor(tenant))).hasSize(2).containsOnly(eventIdOf(tenant));
    assertThat(unpublished(tenant)).isZero();
  }

  @Test
  void keepsEventsWhileKafkaIsFrozenAndPublishesThemAfterwards() {
    var docker = kafka.getDockerClient();
    docker.pauseContainerCmd(kafka.getContainerId()).exec();
    try {
      assertThat(api.postEvent(tenant.key(), "order-42", ORDER).status()).isEqualTo(202);
      relay.drain();
      assertThat(unpublished(tenant)).isEqualTo(1);
    } finally {
      docker.unpauseContainerCmd(kafka.getContainerId()).exec();
    }

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> {
          relay.drain();
          assertThat(unpublished(tenant)).isZero();
        });

    // Kafka may also have kept the attempt that timed out, so allow a repeat but nothing else.
    assertThat(eventIds(messagesFor(tenant))).isNotEmpty().containsOnly(eventIdOf(tenant));
  }

  @Test
  void recreatesTheTopicIfItDisappears() throws Exception {
    api.postEvent(tenant.key(), "first", ORDER);
    relay.drain();
    try (var admin = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
      admin.deleteTopics(List.of(Topics.EVENTS)).all().get();
    }

    api.postEvent(tenant.key(), "second", ORDER);

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> {
          relay.drain();
          assertThat(unpublished(tenant)).isZero();
        });
  }

  /** As when one Kafka partition has no leader and the others are fine. */
  @Test
  @SuppressWarnings("unchecked")
  void oneTenantsFailuresDoNotBlockTheOthers() {
    addEvents(150);
    var healthy = api.createTenant();
    api.postEvent(healthy.key(), "order-42", ORDER);
    KafkaTemplate<String, String> halfBroken = mock(KafkaTemplate.class);
    when(halfBroken.send(anyString(), anyString(), anyString()))
        .thenAnswer(call ->
            tenant.id().toString().equals(call.getArgument(1))
                ? CompletableFuture.failedFuture(new TimeoutException("no leader"))
                : CompletableFuture.completedFuture(null));

    new OutboxRelay(eventsTopic, new OutboxPublisher(outbox, halfBroken, json, clock)).drain();

    assertThat(unpublished(healthy)).isZero();
    assertThat(unpublished(tenant)).isEqualTo(150);
  }

  /** Adds events directly, in one go, and returns their IDs in outbox order. */
  private List<String> addEvents(int count) {
    List<String> ids =
        IntStream.range(0, count).mapToObj(i -> UUID.randomUUID().toString()).toList();
    List<Object[]> rows = new ArrayList<>();
    for (String id : ids) {
      rows.add(new Object[] {UUID.fromString(id), tenant.id(), id});
    }
    jdbc.batchUpdate(
        """
        INSERT INTO events (id, tenant_id, type, payload, idempotency_key, created_at)
        VALUES (?, ?, 'a', '{}', ?, now())
        """,
        rows);
    jdbc.batchUpdate(
        "INSERT INTO outbox (event_id, created_at) VALUES (?, now())",
        ids.stream().map(id -> new Object[] {UUID.fromString(id)}).toList());
    return ids;
  }

  private int unpublished(Api.Tenant owner) {
    return jdbc.queryForObject(
        """
        SELECT count(*) FROM outbox o JOIN events e ON e.id = o.event_id
        WHERE e.tenant_id = ? AND o.published_at IS NULL
        """,
        Integer.class,
        owner.id());
  }

  private String eventIdOf(Api.Tenant owner) {
    return jdbc.queryForObject(
        "SELECT id::text FROM events WHERE tenant_id = ?", String.class, owner.id());
  }

  private List<String> eventIds(List<ConsumerRecord<String, String>> messages) {
    return messages.stream().map(m -> json.readTree(m.value()).at("/eventId").asString()).toList();
  }

  /** Reads the whole topic and keeps this tenant's messages, found by their key. */
  private List<ConsumerRecord<String, String>> messagesFor(Api.Tenant owner) {
    List<ConsumerRecord<String, String>> found = new ArrayList<>();
    try (var consumer = consumers.createConsumer("test-" + UUID.randomUUID(), "")) {
      var partitions =
          consumer.partitionsFor(Topics.EVENTS).stream()
              .map(p -> new TopicPartition(p.topic(), p.partition()))
              .toList();
      consumer.assign(partitions);
      consumer.seekToBeginning(partitions);
      var ends = consumer.endOffsets(partitions);
      while (partitions.stream().anyMatch(p -> consumer.position(p) < ends.get(p))) {
        for (var message : consumer.poll(Duration.ofMillis(200))) {
          if (owner.id().toString().equals(message.key())) {
            found.add(message);
          }
        }
      }
    }
    return found;
  }
}
