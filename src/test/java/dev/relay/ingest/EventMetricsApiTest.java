package dev.relay.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Metrics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@ApiTest
class EventMetricsApiTest {

  private static final String EVENT = "{\"type\": \"order.created\", \"payload\": {}}";

  @Autowired Api api;
  @Autowired Metrics metrics;
  @Autowired OutboxBacklog backlog;
  @Autowired OutboxRelay relay;
  @Autowired JdbcTemplate jdbc;

  @Test
  void countsNewAndRepeatedEventsSeparately() {
    var tenant = api.createTenant();
    double fresh = metrics.count("relay.events.accepted", "result", "new");
    double repeated = metrics.count("relay.events.accepted", "result", "repeated");

    api.postEvent(tenant.key(), "order-1", EVENT);
    api.postEvent(tenant.key(), "order-1", EVENT);
    api.postEvent(tenant.key(), "order-1", EVENT);
    api.postEvent(tenant.key(), "order-2", "{\"type\": \"Not valid\", \"payload\": {}}");

    assertThat(metrics.count("relay.events.accepted", "result", "new") - fresh).isEqualTo(1);
    assertThat(metrics.count("relay.events.accepted", "result", "repeated") - repeated)
        .isEqualTo(2);
  }

  @Test
  void showsHowManyEventsWaitForKafkaAndForHowLong() {
    relay.drain();
    backlog.measure();
    assertThat(metrics.gauge("relay.outbox.waiting")).isZero();
    assertThat(metrics.gauge("relay.outbox.oldest.age")).isZero();

    var tenant = api.createTenant();
    api.postEvent(tenant.key(), "order-1", EVENT);
    api.postEvent(tenant.key(), "order-2", EVENT);
    jdbc.update(
        """
        UPDATE outbox SET created_at = now() - interval '90 seconds'
        WHERE id = (SELECT min(id) FROM outbox WHERE published_at IS NULL)
        """);
    backlog.measure();

    assertThat(metrics.gauge("relay.outbox.waiting")).isEqualTo(2);
    assertThat(metrics.gauge("relay.outbox.oldest.age")).isBetween(89.0, 100.0);
    relay.drain();
  }
}
