package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.relay.common.messaging.BatchSender;
import dev.relay.common.messaging.KafkaTopic;
import dev.relay.common.messaging.Topics;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Deliveries;
import dev.relay.support.Messages;
import dev.relay.support.Subscribers;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

@ApiTest
class RetrySchedulerApiTest {

  private static final Duration OVERDUE = Duration.ofSeconds(-1);

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired Deliveries deliveries;
  @Autowired Messages messages;
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired RetryScheduler scheduler;
  @Autowired RetryPublisher publisher;
  @Autowired DeliveryRepository repository;
  @Autowired KafkaTopic deliveriesTopic;
  @Autowired KafkaTopic deadLetterTopic;
  @Autowired KafkaContainer kafka;
  @Autowired PlatformTransactionManager transactions;
  @Autowired Clock clock;

  private Api.Tenant tenant;
  private Subscribers.Endpoint endpoint;

  @BeforeEach
  void createEndpoint() {
    // Clear what other tests left behind.
    scheduler.queueDueRetries();
    scheduler.sendDeadLetters();
    tenant = api.createTenant();
    endpoint = subscribers.register(tenant, "http://localhost:1/hooks", "order.created");
  }

  @Test
  void queuesARetryWhoseTimeHasCome() {
    UUID delivery = failed(OVERDUE);

    scheduler.queueDueRetries();

    assertThat(deliveries.status(delivery)).isEqualTo("PENDING");
    assertThat(queued()).containsExactly(delivery.toString());
  }

  @Test
  void leavesARetryWhoseTimeHasNotCome() {
    UUID delivery = failed(Duration.ofSeconds(30));

    scheduler.queueDueRetries();

    assertThat(deliveries.status(delivery)).isEqualTo("RETRY_SCHEDULED");
    assertThat(queued()).isEmpty();
  }

  @Test
  void twoSchedulersAtOnceQueueEachRetryOnce() throws Exception {
    List<UUID> all = deliveries.add(tenant, endpoint, 350);
    all.forEach(id -> deliveries.scheduleRetry(id, OVERDUE));
    var barrier = new CyclicBarrier(2);
    Callable<Void> run =
        () -> {
          barrier.await();
          scheduler.queueDueRetries();
          return null;
        };

    try (var pool = Executors.newFixedThreadPool(2)) {
      for (var result : pool.invokeAll(List.of(run, run))) {
        result.get();
      }
    }

    assertThat(queued())
        .containsExactlyInAnyOrderElementsOf(all.stream().map(UUID::toString).toList());
  }

  @Test
  void doesNotWaitForRowsThatAnotherInstanceHolds() {
    UUID held = failed(OVERDUE);
    UUID free = failed(OVERDUE);

    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> {
          jdbc.queryForList("SELECT id FROM deliveries WHERE id = ? FOR UPDATE", held);
          assertThatCode(() ->
                  CompletableFuture.runAsync(scheduler::queueDueRetries).get(5, TimeUnit.SECONDS))
              .doesNotThrowAnyException();
        });

    assertThat(deliveries.status(free)).isEqualTo("PENDING");
    assertThat(deliveries.status(held)).isEqualTo("RETRY_SCHEDULED");
  }

  /** The app dies after Kafka confirms but before Postgres commits: queued twice, never lost. */
  @Test
  void queuesAgainWhenTheConfirmationWasNotSaved() {
    UUID delivery = failed(OVERDUE);

    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> {
          publisher.queueDueRetries(Set.of());
          status.setRollbackOnly();
        });
    assertThat(deliveries.status(delivery)).isEqualTo("RETRY_SCHEDULED");
    scheduler.queueDueRetries();

    assertThat(queued()).hasSize(2).containsOnly(delivery.toString());
  }

  /** As when one Kafka partition has no leader and the others are fine. */
  @Test
  @SuppressWarnings("unchecked")
  void whatKafkaRefusesStaysDueAndDoesNotBlockTheRest() {
    List<UUID> refused = deliveries.add(tenant, endpoint, 150);
    refused.forEach(id -> deliveries.scheduleRetry(id, Duration.ofSeconds(-60)));
    UUID deadAndRefused = deliveries.add(tenant, endpoint);
    deliveries.kill(deadAndRefused);
    var healthy = subscribers.register(tenant, "http://localhost:1/other", "order.created");
    UUID fine = deliveries.add(tenant, healthy);
    deliveries.scheduleRetry(fine, OVERDUE);
    KafkaTemplate<String, String> halfBroken = mock(KafkaTemplate.class);
    when(halfBroken.send(anyString(), anyString(), anyString()))
        .thenAnswer(call ->
            endpoint.id().toString().equals(call.getArgument(1))
                ? CompletableFuture.failedFuture(new TimeoutException("no leader"))
                : CompletableFuture.completedFuture(null));
    var halfBrokenScheduler =
        new RetryScheduler(
            deliveriesTopic,
            deadLetterTopic,
            new RetryPublisher(repository, new BatchSender(halfBroken, json), clock));

    halfBrokenScheduler.queueDueRetries();
    halfBrokenScheduler.sendDeadLetters();

    assertThat(deliveries.status(fine)).isEqualTo("PENDING");
    assertThat(refused).allMatch(id -> deliveries.status(id).equals("RETRY_SCHEDULED"));
    scheduler.sendDeadLetters();
    assertThat(deadLetters()).hasSize(1);
  }

  @Test
  void losesNothingWhileKafkaIsFrozen() {
    UUID delivery = failed(OVERDUE);
    UUID dead = deliveries.add(tenant, endpoint);
    deliveries.kill(dead);
    var docker = kafka.getDockerClient();
    docker.pauseContainerCmd(kafka.getContainerId()).exec();
    try {
      scheduler.queueDueRetries();
      scheduler.sendDeadLetters();
      assertThat(deliveries.status(delivery)).isEqualTo("RETRY_SCHEDULED");
      assertThat(deliveries.attempts(delivery)).isEqualTo(1);
    } finally {
      docker.unpauseContainerCmd(kafka.getContainerId()).exec();
    }

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> {
          scheduler.queueDueRetries();
          scheduler.sendDeadLetters();
          assertThat(deliveries.status(delivery)).isEqualTo("PENDING");
          // Kafka may also have kept the try that timed out, so allow a repeat.
          assertThat(queued()).isNotEmpty().containsOnly(delivery.toString());
          assertThat(deadLetters()).isNotEmpty();
        });
  }

  @Test
  void reportsADeadDeliveryOnceAndWithoutItsPayload() {
    UUID dead = deliveries.add(tenant, endpoint);
    deliveries.kill(dead);

    scheduler.sendDeadLetters();
    scheduler.sendDeadLetters();
    scheduler.queueDueRetries();

    assertThat(deadLetters()).hasSize(1);
    var body = json.readTree(deadLetters().getFirst());
    assertThat(body.at("/deliveryId").asString()).isEqualTo(dead.toString());
    assertThat(body.at("/tenantId").asString()).isEqualTo(tenant.id().toString());
    assertThat(body.at("/eventId").asString()).isEqualTo(dead.toString());
    assertThat(body.at("/endpointId").asString()).isEqualTo(endpoint.id().toString());
    assertThat(body.at("/attemptCount").asInt()).isEqualTo(10);
    assertThat(body.at("/lastStatusCode").asInt()).isEqualTo(503);
    assertThat(body.at("/lastError").asString()).contains("503");
    assertThat(deadLetters().getFirst()).doesNotContain("orderId");
    assertThat(deliveries.status(dead)).isEqualTo("DEAD");
    assertThat(queued()).isEmpty();
  }

  private UUID failed(Duration nextRetry) {
    UUID id = deliveries.add(tenant, endpoint);
    deliveries.setAttempts(id, 1);
    deliveries.scheduleRetry(id, nextRetry);
    return id;
  }

  private List<String> queued() {
    return messages.withKey(Topics.DELIVERIES, endpoint.id()).stream()
        .map(m -> json.readTree(m.value()).at("/deliveryId").asString())
        .toList();
  }

  private List<String> deadLetters() {
    return messages.withKey(Topics.DEAD_LETTER, endpoint.id()).stream()
        .map(m -> m.value())
        .toList();
  }
}
