package dev.relay.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Grafana shows an empty panel, not an error, if a metric doesn't exist. */
@ApiTest
class DashboardApiTest {

  private static final Path DASHBOARD = Path.of("monitoring/grafana/dashboards/relay.json");

  /** A name that isn't followed by a bracket, as functions are, with its labels if it has any. */
  private static final Pattern METRIC =
      Pattern.compile("\\b([a-z]\\w*)(?![\\w(]| \\()(\\{[^}]*})?");

  private static final Pattern LABEL = Pattern.compile("\\w+=\"[^\"]*\"");

  /** Prometheus adds this one itself. */
  private static final String INSTANCE_IS_UP = "up";

  @Autowired PrometheusMeterRegistry registry;
  @Autowired KafkaListenerEndpointRegistry listeners;
  @Autowired Api api;

  @Test
  void onlyUsesMetricsThatRelayExports() {
    List<MatchResult> used =
        JsonMapper.shared().readTree(DASHBOARD).findValues("expr").stream()
            .map(JsonNode::asString)
            .map(query -> query.replaceAll(" by \\([^)]*\\)|\\[[^]]*]|\\bor\\b", ""))
            .flatMap(query -> METRIC.matcher(query).results())
            .filter(metric -> !metric.group(1).equals(INSTANCE_IS_UP))
            .toList();
    assertThat(used).hasSizeGreaterThan(20);

    // Some metrics only exist after the first request, or while the Kafka listeners run.
    api.postEvent(api.createTenant().key(), "order-1", "{\"type\": \"a.b\", \"payload\": {}}");
    listeners.start();
    try {
      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> {
            List<String> exported = registry.scrape().lines().toList();
            assertThat(
                    used.stream()
                        .filter(
                            metric -> exported.stream().noneMatch(line -> matches(line, metric)))
                        .map(MatchResult::group))
                .as("missing metrics")
                .isEmpty();
          });
    } finally {
      listeners.stop();
    }
  }

  private static boolean matches(String line, MatchResult metric) {
    String name = metric.group(1);
    if (!line.startsWith(name + " ") && !line.startsWith(name + "{")) {
      return false;
    }
    // Relay's own metrics list all their values from the start. Others only list what happened.
    return metric.group(2) == null
        || !name.startsWith("relay_")
        || LABEL.matcher(metric.group(2)).results().allMatch(label -> line.contains(label.group()));
  }
}
