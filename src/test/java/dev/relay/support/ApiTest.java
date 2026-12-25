package dev.relay.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/**
 * Runs the whole app against a real Postgres and Kafka. Every test class shares one app and one
 * database, so each test creates its own tenant instead of cleaning up.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
    properties = {
      "relay.admin-key=" + Api.ADMIN_KEY,
      "relay.encryption-key=" + Api.ENCRYPTION_KEY,
      "relay.jwt-key=" + Api.JWT_KEY,
      "relay.endpoints.allow-http=false",
      // Tests publish when they choose to, not on a timer.
      "relay.outbox.enabled=false",
      "relay.delivery.retry.enabled=false",
      // Tests that need the Kafka listeners start them.
      "spring.kafka.listener.auto-startup=false",
      // The fake subscribers run on localhost.
      "relay.delivery.allow-private-addresses=true",
      "relay.delivery.connect-timeout=500ms",
      "relay.delivery.total-timeout=1s",
      "relay.delivery.breaker.open-for=1s",
      // Google is a fake, see Gemini. Tests ask it when they choose to, not on a timer.
      "relay.diagnosis.api-key=" + Gemini.KEY,
      "relay.diagnosis.poll-interval=1h",
      "relay.diagnosis.timeout=1s",
      // All tests share one database, so they would use up the real limit.
      "relay.diagnosis.limits.total-per-day=100000",
      // Tests get a simpler registry by default, without the names that Prometheus sees.
      "management.prometheus.metrics.export.enabled=true",
      // Give up quickly in the test that freezes Kafka.
      "spring.kafka.producer.properties.max.block.ms=2000",
      "spring.kafka.producer.properties.request.timeout.ms=2000",
      "spring.kafka.producer.properties.delivery.timeout.ms=3000"
    })
@AutoConfigureMockMvc
@Import({
  ContainersTestConfiguration.class,
  Api.class,
  Subscribers.class,
  Messages.class,
  Deliveries.class,
  Metrics.class,
  RateLimits.class,
  Gemini.class
})
public @interface ApiTest {}
