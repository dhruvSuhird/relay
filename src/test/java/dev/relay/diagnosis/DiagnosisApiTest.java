package dev.relay.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.delivery.AttemptFailed;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.CapturedLogs;
import dev.relay.support.Deliveries;
import dev.relay.support.Gemini;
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
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** From a request for a diagnosis to the answer that the tenant reads. */
@ApiTest
class DiagnosisApiTest {

  @RegisterExtension final CapturedLogs logs = new CapturedLogs();

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired Deliveries deliveries;
  @Autowired Gemini gemini;
  @Autowired Metrics metrics;
  @Autowired JdbcTemplate jdbc;
  @Autowired DiagnosisRequests requests;
  @Autowired DiagnosisRepository diagnoses;
  @Autowired DiagnosisMetrics diagnosisMetrics;
  @Autowired DiagnosisProperties properties;
  @Autowired GeminiClient client;
  @Autowired Clock clock;

  private Api.Tenant tenant;
  private Subscribers.Endpoint endpoint;
  private DiagnosisJob job;

  @BeforeEach
  void createFailingEndpoint() {
    // Other tests cause failures too.
    jdbc.update(
        "UPDATE diagnoses SET status = 'FAILED', next_try_at = NULL WHERE status = 'WAITING'");
    gemini.answers(Gemini.GOOD_ANSWER);
    tenant = api.createTenant();
    endpoint = subscribers.register(tenant, "http://localhost:1/hooks", "order.created");
    job = newJob();
    for (int i = 0; i < 4; i++) {
      deliveries.fail(tenant, endpoint, 503, "The endpoint answered 503", Duration.ofSeconds(60));
    }
    deliveries.fail(
        tenant, endpoint, null, "Timed out waiting for the endpoint", Duration.ofSeconds(20));
  }

  @Test
  void theTenantCanReadTheAnswer() {
    double done = metrics.count("relay.diagnoses", "result", "done");
    long asked = metrics.timer("relay.diagnosis.time").count();
    announce();
    assertThat(read().status()).as("not ready yet").isEqualTo(404);

    job.run();

    var answer = read();
    assertThat(answer.status()).as(answer.text()).isEqualTo(200);
    assertThat(answer.string("/endpointId")).isEqualTo(endpoint.id().toString());
    assertThat(answer.string("/summary")).contains("503");
    assertThat(answer.string("/likelyCause")).contains("down or overloaded");
    assertThat(answer.size("/nextSteps")).isEqualTo(2);
    assertThat(answer.string("/nextSteps/0")).contains("running");
    assertThat(answer.string("/basedOn/0/failure")).isEqualTo("TIMED_OUT");
    assertThat(answer.string("/basedOn/0/count")).isEqualTo("1");
    assertThat(answer.string("/basedOn/1/failure")).isEqualTo("BAD_STATUS");
    assertThat(answer.string("/basedOn/1/statusCode")).isEqualTo("503");
    assertThat(answer.string("/basedOn/1/count")).isEqualTo("4");
    assertThat(answer.string("/writtenByAi")).isEqualTo("true");
    assertThat(answer.string("/model")).isEqualTo(properties.model());
    assertThat(answer.string("/workedSince")).isEqualTo("false");
    assertThat(answer.string("/createdAt")).isNotEmpty();
    assertThat(metrics.count("relay.diagnoses", "result", "done") - done).isEqualTo(1);
    assertThat(metrics.timer("relay.diagnosis.time").count() - asked).isEqualTo(1);
  }

  /** Otherwise an old answer would worry a tenant whose endpoint is fine. */
  @Test
  void theAnswerSaysWhetherTheEndpointHasWorkedSince() {
    announce();
    job.run();
    jdbc.update(
        "UPDATE diagnoses SET created_at = now() - interval '1 minute' WHERE endpoint_id = ?",
        endpoint.id());

    deliveries.succeed(tenant, endpoint, Duration.ZERO);

    assertThat(read().string("/workedSince")).isEqualTo("true");
  }

  @Test
  void otherTenantsAndUnknownEndpointsGet404() {
    announce();
    job.run();
    var other = api.createTenant();

    assertThat(api.get(other.key(), path()).status()).isEqualTo(404);
    api.delete(tenant.key(), "/v1/endpoints/" + endpoint.id());
    assertThat(read().status()).as("deleted").isEqualTo(404);
  }

  /** The heart of this module: whatever Relay knows about the tenant stays here. */
  @Test
  void nothingPrivateIsSentToGoogle() {
    jdbc.update("UPDATE tenants SET name = 'marker-tenant' WHERE id = ?", tenant.id());
    jdbc.update(
        "UPDATE endpoints SET url = 'https://user:marker-password@marker-host.example/marker-path',"
            + " event_types = '{marker.type}' WHERE id = ?",
        endpoint.id());
    jdbc.update(
        "UPDATE events SET type = 'marker.type', payload = '{\"marker\": \"marker-payload\"}',"
            + " idempotency_key = 'marker-key-' || id WHERE tenant_id = ?",
        tenant.id());
    deliveries.fail(tenant, endpoint, null, "marker-error from elsewhere", Duration.ZERO);
    announce();

    job.run();

    assertThat(gemini.requests()).hasSize(1);
    var request = gemini.requests().getFirst();
    String everything = request.getUrl() + request.getHeaders() + request.getBodyAsString();
    assertThat(everything)
        .contains("503")
        .doesNotContainIgnoringCase("marker")
        .doesNotContain(endpoint.secret(), tenant.key(), Api.ENCRYPTION_KEY, Api.ADMIN_KEY)
        .doesNotContain(tenant.id().toString(), endpoint.id().toString());
    List<String> ids =
        jdbc.queryForList(
            "SELECT id::text FROM deliveries WHERE tenant_id = ?", String.class, tenant.id());
    assertThat(ids).hasSize(6).noneMatch(everything::contains);
  }

  @Test
  void theKeyIsOnlyInAHeader() {
    announce();
    job.run();

    var request = gemini.requests().getFirst();
    assertThat(request.getHeader("x-goog-api-key")).isEqualTo(Gemini.KEY);
    assertThat(request.getUrl() + request.getBodyAsString()).doesNotContain(Gemini.KEY);
    assertThat(request.getUrl()).contains(properties.model());
  }

  @Test
  void theLogsShowWhatHappenedButNotTheAnswer() {
    announce();
    job.run();

    assertThat(logs.lines())
        .anySatisfy(line -> {
          assertThat(line.text()).isEqualTo("Diagnosis ready");
          assertThat(line.ids())
              .containsEntry("tenantId", tenant.id().toString())
              .containsEntry("endpointId", endpoint.id().toString());
        });
    assertThat(logs.lines())
        .noneMatch(line -> line.text().contains("overloaded"))
        .noneMatch(line -> line.text().contains("BAD_STATUS"))
        .noneMatch(line -> line.text().contains(Gemini.KEY));
  }

  @Test
  void twoInstancesAskOnce() throws Exception {
    gemini.answersAfter(300, Gemini.GOOD_ANSWER);
    announce();
    var barrier = new CyclicBarrier(2);
    Callable<Void> run =
        () -> {
          var instance = newJob();
          barrier.await();
          instance.run();
          return null;
        };

    try (var pool = Executors.newFixedThreadPool(2)) {
      for (var result : pool.invokeAll(List.of(run, run))) {
        result.get();
      }
    }

    assertThat(gemini.requests()).hasSize(1);
    assertThat(status()).isEqualTo("DONE");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Sorry, I can't help with that.",
        "{\"summary\": \"Only this\"}",
        "{\"summary\": \" \", \"likelyCause\": \"x\", \"nextSteps\": [\"x\"]}",
        "{\"summary\": \"x\", \"likelyCause\": \"x\", \"nextSteps\": []}",
        "{\"summary\": \"x\", \"likelyCause\": \"x\", \"nextSteps\": [\"a\", \"b\", \"c\", \"d\"]}",
        "{\"summary\": \"x\", \"likelyCause\": \"x\", \"nextSteps\": [null]}",
        "null",
        ""
      })
  void anAnswerInTheWrongFormatIsDiscarded(String answer) {
    gemini.answers(answer);
    announce();

    job.run();

    assertThat(status()).isEqualTo("WAITING");
    assertThat(read().status()).isEqualTo(404);
    assertThat(logs.lines()).anyMatch(line -> line.text().contains("the answer can't be used"));
  }

  @Test
  void anAnswerThatIsTooLongIsDiscarded() {
    gemini.answers(Gemini.GOOD_ANSWER.replace("503", "x".repeat(1000)));
    announce();

    job.run();

    assertThat(status()).isEqualTo("WAITING");
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 429, 500, 503})
  void afterAnErrorItWaitsAndGivesUpAfterTheThirdTry(int error) {
    double failed = metrics.count("relay.diagnoses", "result", "failed");
    gemini.failsWith(error);
    announce();

    job.run();
    assertThat(gemini.requests()).as("no hidden retries").hasSize(1);
    assertThat(secondsUntilNextTry()).isBetween(45, 65);
    newJob().run();
    assertThat(gemini.requests()).as("too early").hasSize(1);
    makeDue();
    newJob().run();
    assertThat(secondsUntilNextTry()).isBetween(285, 305);
    makeDue();
    newJob().run();

    assertThat(gemini.requests()).hasSize(3);
    assertThat(status()).isEqualTo("FAILED");
    assertThat(metrics.count("relay.diagnoses", "result", "failed") - failed).isEqualTo(1);
    assertThat(logs.lines())
        .anyMatch(line -> line.text().contains("Google answered " + error))
        .noneMatch(line -> line.text().contains("details from Google"));
  }

  /** Otherwise many failing endpoints would use up their tries while Google refuses everything. */
  @Test
  void afterAnErrorTheInstanceLeavesGoogleAloneForAWhile() {
    gemini.failsWith(429);
    announce();
    var second = subscribers.register(tenant, "http://localhost:1/second", "order.created");
    for (int i = 0; i < 5; i++) {
      deliveries.fail(tenant, second, 500, "The endpoint answered 500", Duration.ZERO);
    }
    requests.onFailure(new AttemptFailed(tenant.id(), second.id()));

    job.run();
    job.run();

    assertThat(gemini.requests()).hasSize(1);
  }

  @Test
  void aSlowAnswerIsNotWaitedFor() {
    gemini.trickles(5000, Gemini.GOOD_ANSWER);
    announce();
    long start = System.nanoTime();

    job.run();

    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
    assertThat(status()).isEqualTo("WAITING");
    assertThat(logs.lines()).anyMatch(line -> line.text().contains("no answer in time"));
  }

  /** The third try belonged to an instance that stopped before it could save the result. */
  @Test
  void aRequestThatIsStillOpenAfterItsLastTryEnds() {
    announce();
    jdbc.update("UPDATE diagnoses SET tries = 3 WHERE endpoint_id = ?", endpoint.id());

    job.run();

    assertThat(gemini.requests()).isEmpty();
    assertThat(status()).isEqualTo("FAILED");
  }

  private DiagnosisJob newJob() {
    return new DiagnosisJob(diagnoses, client, properties, diagnosisMetrics, clock);
  }

  private void announce() {
    requests.onFailure(new AttemptFailed(tenant.id(), endpoint.id()));
  }

  /** A minute early, because the database has its own clock. */
  private void makeDue() {
    jdbc.update(
        "UPDATE diagnoses SET next_try_at = now() - interval '1 minute' WHERE endpoint_id = ?",
        endpoint.id());
  }

  private int secondsUntilNextTry() {
    return jdbc.queryForObject(
        "SELECT extract(epoch FROM next_try_at - now())::int FROM diagnoses WHERE endpoint_id = ?",
        Integer.class,
        endpoint.id());
  }

  private String status() {
    return jdbc.queryForObject(
        "SELECT status FROM diagnoses WHERE endpoint_id = ?", String.class, endpoint.id());
  }

  private String path() {
    return "/v1/endpoints/" + endpoint.id() + "/diagnosis";
  }

  private Api.Response read() {
    return api.get(tenant.key(), path());
  }
}
