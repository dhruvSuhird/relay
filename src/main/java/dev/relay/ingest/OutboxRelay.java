package dev.relay.ingest;

import dev.relay.common.messaging.KafkaRelay;
import dev.relay.common.messaging.KafkaTopic;
import org.springframework.stereotype.Component;

/** Empties the outbox. */
@Component
class OutboxRelay {

  private final KafkaRelay relay;
  private final OutboxPublisher publisher;

  OutboxRelay(KafkaTopic eventsTopic, OutboxPublisher publisher) {
    this.relay = new KafkaRelay("events", eventsTopic);
    this.publisher = publisher;
  }

  void drain() {
    relay.drain(publisher::publishBatch);
  }
}
