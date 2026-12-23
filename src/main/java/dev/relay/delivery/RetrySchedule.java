package dev.relay.delivery;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

/** Every instance runs these; {@link RetryPublisher} keeps them from taking the same rows. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("relay.delivery.retry.enabled")
class RetrySchedule {

  private final RetryScheduler scheduler;

  RetrySchedule(RetryScheduler scheduler) {
    this.scheduler = scheduler;
  }

  @Scheduled(fixedDelayString = "${relay.delivery.retry.poll-interval}")
  void queueDueRetries() {
    scheduler.queueDueRetries();
  }

  @Scheduled(fixedDelayString = "${relay.delivery.retry.poll-interval}")
  void recoverLostDeliveries() {
    scheduler.recoverLostDeliveries();
  }

  @Scheduled(fixedDelayString = "${relay.delivery.retry.poll-interval}")
  void sendDeadLetters() {
    scheduler.sendDeadLetters();
  }
}
