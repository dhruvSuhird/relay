package dev.relay.ingest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty("relay.outbox.enabled")
class OutboxSchedule {

  private final OutboxRelay relay;

  OutboxSchedule(OutboxRelay relay) {
    this.relay = relay;
  }

  /** The delay counts from the end of the last run, so slow runs never overlap. */
  @Scheduled(fixedDelayString = "${relay.outbox.poll-interval}")
  void run() {
    relay.drain();
  }
}
