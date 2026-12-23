package dev.relay.delivery;

import dev.relay.common.messaging.KafkaRelay;
import dev.relay.common.messaging.KafkaTopic;
import org.springframework.stereotype.Component;

/** Queues failed deliveries again when their time has come, and reports the dead ones. */
@Component
class RetryScheduler {

  private final KafkaRelay retries;
  private final KafkaRelay deadLetters;

  RetryScheduler(KafkaTopic deliveriesTopic, KafkaTopic deadLetterTopic, RetryPublisher publisher) {
    this.retries = new KafkaRelay("retries", deliveriesTopic, publisher::queueDueRetries);
    this.deadLetters = new KafkaRelay("dead letters", deadLetterTopic, publisher::sendDeadLetters);
  }

  void queueDueRetries() {
    retries.drain();
  }

  void sendDeadLetters() {
    deadLetters.drain();
  }
}
