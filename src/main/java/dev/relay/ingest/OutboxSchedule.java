package dev.relay.ingest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("relay.outbox.enabled")
class OutboxSchedule {

  private final OutboxRelay relay;
  private final OutboxBacklog backlog;

  OutboxSchedule(OutboxRelay relay, OutboxBacklog backlog) {
    this.relay = relay;
    this.backlog = backlog;
  }

  /** The delay counts from the end of the last run, so slow runs never overlap. */
  @Scheduled(fixedDelayString = "${relay.outbox.poll-interval}")
  void run() {
    relay.drain();
  }

  @Scheduled(fixedDelayString = "${relay.backlog-interval}")
  void measureBacklog() {
    backlog.measure();
  }
}
