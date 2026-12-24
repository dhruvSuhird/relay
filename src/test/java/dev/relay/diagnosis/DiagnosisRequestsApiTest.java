package dev.relay.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.delivery.AttemptFailed;
import dev.relay.delivery.RecentAttempts;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Deliveries;
import dev.relay.support.Metrics;
import dev.relay.support.Subscribers;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** When Relay asks for a diagnosis, and when it doesn't. */
@ApiTest
class DiagnosisRequestsApiTest {

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired Deliveries deliveries;
  @Autowired Metrics metrics;
  @Autowired JdbcTemplate jdbc;
  @Autowired DiagnosisRequests requests;
  @Autowired DiagnosisRepository diagnoses;
  @Autowired DiagnosisMetrics diagnosisMetrics;
  @Autowired DiagnosisProperties properties;
  @Autowired RecentAttempts attempts;
  @Autowired PlatformTransactionManager transactions;
  @Autowired Clock clock;

  private Api.Tenant tenant;
  private Subscribers.Endpoint endpoint;

  @BeforeEach
  void createEndpoint() {
    tenant = api.createTenant();
    endpoint = register(tenant);
  }

  @Test
  void asksAfterFiveFailuresInARow() {
    fail(4, 503);
    announce();
    assertThat(statuses()).isEmpty();

    fail(1, 503);
    announce();

    assertThat(statuses()).containsExactly("WAITING");
  }

  @Test
  void aSuccessInBetweenStartsTheCountAgain() {
    fail(4, 503);
    age(Duration.ofMinutes(1));
    deliveries.succeed(tenant, endpoint, Duration.ofSeconds(30));
    fail(4, 503);

    announce();

    assertThat(statuses()).isEmpty();
  }

  @Test
  void skippedAttemptsAreNotFailures() {
    fail(4, 503);
    for (int i = 0; i < 5; i++) {
      deliveries.skip(tenant, endpoint, Duration.ofSeconds(1));
    }

    announce();

    assertThat(statuses()).isEmpty();
  }

  @Test
  void asksOnceHoweverManyFailuresArriveTogether() throws Exception {
    fail(8, 503);
    var barrier = new CyclicBarrier(8);
    Callable<Void> run =
        () -> {
          barrier.await();
          announce();
          return null;
        };

    try (var pool = Executors.newFixedThreadPool(8)) {
      for (var result : pool.invokeAll(List.of(run, run, run, run, run, run, run, run))) {
        result.get();
      }
    }

    assertThat(statuses()).containsExactly("WAITING");
  }

  @Test
  void doesNotAskAgainAboutTheSameFailures() {
    fail(5, 503);
    announce();
    age(Duration.ofHours(3));
    fail(5, 503);

    announce();

    assertThat(statuses()).hasSize(1);
  }

  /**
   * For example after a fixed address: first the host was unknown, now the endpoint wants a login.
   */
  @Test
  void asksAgainWhenTheFailuresChange() {
    fail(5, 503);
    announce();
    fail(1, 401);
    announce();
    assertThat(statuses()).as("not within an hour").hasSize(1);

    age(Duration.ofMinutes(61));
    announce();

    assertThat(statuses()).hasSize(2);
  }

  @Test
  void asksAgainWhenTheEndpointHasWorkedInBetween() {
    fail(5, 503);
    announce();
    age(Duration.ofMinutes(61));
    deliveries.succeed(tenant, endpoint, Duration.ofSeconds(30));
    fail(5, 503);

    announce();

    assertThat(statuses()).hasSize(2);
  }

  @Test
  void aTenantHasALimitPerDay() {
    double refused = metrics.count("relay.diagnoses", "result", "refused");
    var limited = withLimits(2, 100_000);
    var other = api.createTenant();
    for (int i = 0; i < 3; i++) {
      endpoint = register(tenant);
      fail(5, 503);
      announce(limited);
    }

    assertThat(statuses()).as("the third endpoint").containsExactly("REFUSED");
    assertThat(metrics.count("relay.diagnoses", "result", "refused") - refused).isEqualTo(1);
    tenant = other;
    endpoint = register(other);
    fail(5, 503);
    announce(limited);
    assertThat(statuses()).as("another tenant").containsExactly("WAITING");
  }

  @Test
  void allTenantsTogetherHaveALimitPerDay() {
    int used =
        jdbc.queryForObject(
            """
            SELECT count(*) FROM diagnoses
            WHERE status <> 'REFUSED' AND created_at > now() - interval '1 day'
            """,
            Integer.class);
    var limited = withLimits(100_000, used + 1);
    fail(5, 503);
    announce(limited);
    assertThat(statuses()).containsExactly("WAITING");

    tenant = api.createTenant();
    endpoint = register(tenant);
    fail(5, 503);
    announce(limited);

    assertThat(statuses()).containsExactly("REFUSED");
  }

  @Test
  void triesAgainAnHourAfterALimitRefused() {
    var limited = withLimits(0, 100_000);
    fail(5, 503);
    announce(limited);
    announce(limited);
    assertThat(statuses()).as("refused once, not with every failure").containsExactly("REFUSED");
    age(Duration.ofMinutes(61));

    announce();

    assertThat(statuses()).containsExactly("REFUSED", "WAITING");
  }

  /** Built by hand, so it needs its own transaction. */
  private DiagnosisRequests withLimits(int perTenant, int total) {
    var limits =
        new DiagnosisProperties.Limits(properties.limits().pausePerEndpoint(), perTenant, total);
    return new DiagnosisRequests(
        diagnoses, attempts, properties.with(limits), diagnosisMetrics, clock);
  }

  private void announce(DiagnosisRequests limited) {
    new TransactionTemplate(transactions)
        .executeWithoutResult(
            status -> limited.onFailure(new AttemptFailed(tenant.id(), endpoint.id())));
  }

  private void announce() {
    requests.onFailure(new AttemptFailed(tenant.id(), endpoint.id()));
  }

  private Subscribers.Endpoint register(Api.Tenant owner) {
    return subscribers.register(owner, "http://localhost:1/hooks", "order.created");
  }

  private void fail(int times, int status) {
    for (int i = 0; i < times; i++) {
      deliveries.fail(
          tenant, endpoint, status, "The endpoint answered " + status, Duration.ofSeconds(0));
    }
  }

  /** Moves everything about this endpoint into the past. */
  private void age(Duration by) {
    for (String[] column :
        List.of(
            new String[] {"diagnoses", "created_at"},
            new String[] {"delivery_attempts", "attempted_at"})) {
      jdbc.update(
          "UPDATE %1$s SET %2$s = %2$s - make_interval(secs => ?) WHERE endpoint_id = ?"
              .formatted((Object[]) column),
          by.toSeconds(),
          endpoint.id());
    }
  }

  private List<String> statuses() {
    return jdbc.queryForList(
        "SELECT status FROM diagnoses WHERE endpoint_id = ? ORDER BY created_at",
        String.class,
        endpoint.id());
  }
}
