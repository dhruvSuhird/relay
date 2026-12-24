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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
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
  @Autowired DeliveryStore store;
  @Autowired DeliveryMetrics metrics;
  @Autowired DeliveryProperties properties;
  @Autowired RetryPolicy retries;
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
    List<UUID> all = new ArrayList<>();
    List<UUID> endpoints = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      var owner = api.createTenant();
      var target = subscribers.register(owner, "http://localhost:1/hooks", "order.created");
      endpoints.add(target.id());
      all.addAll(deliveries.add(owner, target, 60));
    }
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

    assertThat(endpoints.stream().flatMap(id -> queued(id).stream()))
        .containsExactlyInAnyOrderElementsOf(all.stream().map(UUID::toString).toList());
  }

  /**
   * A worker can read the message before the scheduler has saved PENDING. If putting the delivery
   * back did nothing then, no message and no due time would be left, and it would be lost.
   */
  @Test
  void aDeliveryPutBackWhileItIsBeingQueuedIsNotLost() throws Exception {
    UUID delivery = failed(OVERDUE);
    var putBack = new CompletableFuture<Void>();

    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> {
          publisher.queueDueRetries(Set.of(), Set.of());
          CompletableFuture.runAsync(() -> store.postpone(delivery))
              .whenComplete((done, e) -> putBack.complete(null));
          // Long enough for the other thread to reach the row.
          putBack.completeOnTimeout(null, 500, TimeUnit.MILLISECONDS).join();
        });

    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(deliveries.status(delivery)).isEqualTo("RETRY_SCHEDULED"));
  }

  /** Otherwise a tenant that can't send faster would have its backlog circle through Kafka. */
  @Test
  void aLargeBacklogIsQueuedInPartsAndDoesNotHoldUpOtherTenants() {
    List<UUID> backlog = deliveries.add(tenant, endpoint, 450);
    backlog.forEach(id -> deliveries.scheduleRetry(id, Duration.ofSeconds(-60)));
    var other = api.createTenant();
    var otherEndpoint = subscribers.register(other, "http://localhost:1/hooks", "order.created");
    UUID behind = deliveries.add(other, otherEndpoint);
    deliveries.scheduleRetry(behind, OVERDUE);

    scheduler.queueDueRetries();

    assertThat(queued()).hasSizeBetween(100, 200);
    assertThat(deliveries.status(behind)).isEqualTo("PENDING");
    int before = queued().size();
    scheduler.queueDueRetries();
    assertThat(queued()).hasSizeGreaterThan(before);
  }

  @Test
  void findsADeliveryWhoseWorkerDied() {
    UUID lost = deliveries.add(tenant, endpoint);
    deliveries.claim(lost, Duration.ofSeconds(40));

    scheduler.recoverLostDeliveries();

    assertThat(deliveries.status(lost)).isEqualTo("RETRY_SCHEDULED");
    var attempts = api.get(tenant.key(), "/v1/deliveries/" + lost + "/attempts");
    assertThat(attempts.size("/items")).isEqualTo(1);
    assertThat(attempts.string("/items/0/error")).contains("unknown");
    scheduler.queueDueRetries();
    assertThat(queued()).containsExactly(lost.toString());
  }

  /** A worker that was only very slow must not overwrite what has happened since. */
  @Test
  void aResultThatComesTooLateIsIgnored() {
    UUID delivery = deliveries.add(tenant, endpoint);
    Instant longAgo = clock.instant().minusSeconds(40);
    var slowWorker =
        new DeliveryStore(repository, properties, retries, Clock.fixed(longAgo, ZoneOffset.UTC));
    var claim = inTransaction(() -> slowWorker.claim(delivery)).orElseThrow();
    scheduler.recoverLostDeliveries();

    store.finish(claim, new SendResult(200, null, 40_000L));
    store.abandon(claim, "The endpoint was paused");

    assertThat(deliveries.status(delivery)).isEqualTo("RETRY_SCHEDULED");
    assertThat(deliveries.attempts(delivery)).isEqualTo(1);
  }

  private <T> T inTransaction(Supplier<T> work) {
    return new TransactionTemplate(transactions).execute(status -> work.get());
  }

  @Test
  void leavesADeliveryThatIsStillBeingSent() {
    UUID sending = deliveries.add(tenant, endpoint);
    deliveries.claim(sending, Duration.ofSeconds(20));

    scheduler.recoverLostDeliveries();

    assertThat(deliveries.status(sending)).isEqualTo("IN_FLIGHT");
    assertThat(deliveries.attempts(sending)).isZero();
  }

  /** Otherwise a delivery that crashes Relay every time would be sent forever. */
  @Test
  void anAttemptLostWithItsWorkerCountsToo() {
    UUID lost = deliveries.add(tenant, endpoint);
    deliveries.setAttempts(lost, 9);
    deliveries.claim(lost, Duration.ofSeconds(40));

    scheduler.recoverLostDeliveries();

    assertThat(deliveries.status(lost)).isEqualTo("DEAD");
    assertThat(deliveries.attempts(lost)).isEqualTo(10);
  }

  @Test
  void twoInstancesRecordALostAttemptOnce() throws Exception {
    List<UUID> lost = deliveries.add(tenant, endpoint, 150);
    lost.forEach(id -> deliveries.claim(id, Duration.ofSeconds(40)));

    try (var pool = Executors.newFixedThreadPool(2)) {
      Callable<Void> run =
          () -> {
            scheduler.recoverLostDeliveries();
            return null;
          };
      for (var result : pool.invokeAll(List.of(run, run))) {
        result.get();
      }
    }

    assertThat(lost).allMatch(id -> deliveries.attempts(id) == 1);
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
          publisher.queueDueRetries(Set.of(), Set.of());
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
            new RetryPublisher(repository, new BatchSender(halfBroken, json), clock),
            store,
            metrics);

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
      // Together, as in the running app, because each one waits for its timeouts. Kafka's admin
      // client sometimes waits until Kafka is back, so don't wait for the end of both.
      CompletableFuture.allOf(
              CompletableFuture.runAsync(scheduler::queueDueRetries),
              CompletableFuture.runAsync(scheduler::sendDeadLetters))
          .completeOnTimeout(null, 12, TimeUnit.SECONDS)
          .join();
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
    return queued(endpoint.id());
  }

  private List<String> queued(UUID endpointId) {
    return messages.withKey(Topics.DELIVERIES, endpointId).stream()
        .map(m -> json.readTree(m.value()).at("/deliveryId").asString())
        .toList();
  }

  private List<String> deadLetters() {
    return messages.withKey(Topics.DEAD_LETTER, endpoint.id()).stream()
        .map(m -> m.value())
        .toList();
  }
}
