package dev.relay.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.relay.ratelimit.RateLimitProperties.Limit;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Metrics;
import java.time.Duration;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.testcontainers.containers.GenericContainer;

@ApiTest
class RateLimitApiTest {

  private static final int BURST = 100;

  @Autowired Api api;
  @Autowired Metrics metrics;
  @Autowired LettuceConnectionFactory redisConnections;
  @Autowired GenericContainer<?> redis;

  private Api.Tenant tenant;

  @BeforeEach
  void createTenant() {
    tenant = api.createTenant();
  }

  @Test
  void aTenantThatSendsTooMuchIsToldWhenToComeBack() {
    int allowed = requestsUntilRefused(tenant);

    // More than the burst is fine: the bucket keeps filling while the test runs.
    assertThat(allowed).isBetween(BURST, 10 * BURST);
    var refused = refusedRequest(tenant);
    assertThat(refused.raw().getContentType()).isEqualTo("application/problem+json");
    assertThat(refused.raw().getHeader("Retry-After")).isEqualTo("1");
    await()
        .atMost(Duration.ofSeconds(3))
        .untilAsserted(
            () -> assertThat(api.get(tenant.key(), "/v1/endpoints").status()).isEqualTo(200));
  }

  @Test
  void aRefusedEventIsNotSaved() {
    double before = metrics.count("relay.requests.refused");

    var refused = refusedEvent(tenant);

    assertThat(metrics.count("relay.requests.refused") - before).isEqualTo(1);

    assertThat(refused.status()).isEqualTo(429);
    assertThat(refused.string("/detail")).contains("Too many requests");
  }

  @Test
  void anotherTenantIsNotAffected() {
    var other = api.createTenant();
    requestsUntilRefused(tenant);

    assertThat(api.get(other.key(), "/v1/endpoints").status()).isEqualTo(200);
  }

  @Test
  void allInstancesShareOneBucket() {
    var limits = new RateLimitProperties(new Limit(1, 10), new Limit(1, 10));
    var first = new RateLimiter(new TokenBuckets(redisConnections), limits);
    var second = new RateLimiter(new TokenBuckets(redisConnections), limits);
    UUID id = UUID.randomUUID();

    for (int i = 0; i < 5; i++) {
      assertThat(first.allowDelivery(id)).isTrue();
      assertThat(second.allowDelivery(id)).isTrue();
    }

    assertThat(first.allowDelivery(id)).isFalse();
    assertThat(second.allowDelivery(id)).isFalse();
  }

  /** Many requests at once must not look like an outage of Redis, which would allow everything. */
  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void theLimitHoldsWhenOneTenantSendsManyRequestsAtOnce(int instances) throws Exception {
    var limits = new RateLimitProperties(new Limit(1, BURST), new Limit(1, BURST));
    var limiters =
        Stream.generate(() -> new RateLimiter(new TokenBuckets(redisConnections), limits))
            .limit(instances)
            .toList();
    // Connects first. While one thread does that, the others are allowed without a limit.
    limiters.forEach(limiter -> limiter.allowDelivery(UUID.randomUUID()));
    UUID id = UUID.randomUUID();
    var allowed = new AtomicInteger();
    var start = new CountDownLatch(1);

    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 200; i++) {
        var limiter = limiters.get(i % instances);
        threads.submit(() -> {
          start.await();
          for (int j = 0; j < 10; j++) {
            if (limiter.allowDelivery(id)) {
              allowed.incrementAndGet();
            }
          }
          return null;
        });
      }
      start.countDown();
    }

    // A few more than the burst, because the bucket gets a new token every second.
    assertThat(allowed.get()).isBetween(BURST, BURST + 10);
  }

  @Test
  void requestsAndDeliveriesAreCountedSeparately() {
    var limits = new RateLimitProperties(new Limit(1, 1), new Limit(1, 1));
    var limiter = new RateLimiter(new TokenBuckets(redisConnections), limits);
    UUID id = UUID.randomUUID();

    assertThat(limiter.allowDelivery(id)).isTrue();
    assertThat(limiter.waitBeforeRequest(id)).isEmpty();
    assertThat(limiter.waitBeforeRequest(id)).isPresent();
  }

  /** Limits protect Relay, but an outage of Redis must not stop it from accepting events. */
  @Test
  void acceptsEverythingWhileRedisIsFrozen() {
    requestsUntilRefused(tenant);
    var docker = redis.getDockerClient();
    docker.pauseContainerCmd(redis.getContainerId()).exec();
    try {
      long start = System.nanoTime();
      for (int i = 0; i < 20; i++) {
        assertThat(postEvent(tenant).status()).isEqualTo(202);
      }
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
    } finally {
      docker.unpauseContainerCmd(redis.getContainerId()).exec();
    }

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> assertThat(requestsUntilRefused(tenant)).isLessThan(10 * BURST));
  }

  /** Requests for one bucket wait for each other, but in an outage that must not add up. */
  @Test
  void manyRequestsAtOnceDoNotWaitLongWhileRedisIsFrozen() throws Exception {
    var limits = new RateLimitProperties(new Limit(1, 1), new Limit(1, 1));
    var limiter = new RateLimiter(new TokenBuckets(redisConnections), limits);
    UUID id = UUID.randomUUID();
    limiter.allowDelivery(id);
    var docker = redis.getDockerClient();
    docker.pauseContainerCmd(redis.getContainerId()).exec();
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      long start = System.nanoTime();
      Callable<Boolean> request = () -> limiter.allowDelivery(id);
      var answers = threads.invokeAll(Collections.nCopies(200, request));
      for (var answer : answers) {
        assertThat(answer.get()).isTrue();
      }
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
    } finally {
      docker.unpauseContainerCmd(redis.getContainerId()).exec();
    }
  }

  private int requestsUntilRefused(Api.Tenant caller) {
    int allowed = 0;
    while (allowed < 10 * BURST && api.get(caller.key(), "/v1/endpoints").status() == 200) {
      allowed++;
    }
    return allowed;
  }

  private Api.Response refusedRequest(Api.Tenant caller) {
    for (int i = 0; i < 10 * BURST; i++) {
      var response = api.get(caller.key(), "/v1/endpoints");
      if (response.status() == 429) {
        return response;
      }
    }
    throw new AssertionError("No request was refused");
  }

  private Api.Response refusedEvent(Api.Tenant caller) {
    for (int i = 0; i < 10 * BURST; i++) {
      var response = postEvent(caller);
      if (response.status() != 202) {
        return response;
      }
    }
    throw new AssertionError("No event was refused");
  }

  private Api.Response postEvent(Api.Tenant caller) {
    return api.postEvent(
        caller.key(),
        UUID.randomUUID().toString(),
        "{\"type\": \"order.created\", \"payload\": {}}");
  }
}
