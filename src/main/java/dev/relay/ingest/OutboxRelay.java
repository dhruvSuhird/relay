package dev.relay.ingest;

import dev.relay.common.messaging.KafkaRelay;
import dev.relay.common.messaging.KafkaTopic;
import org.springframework.stereotype.Component;

/** Empties the outbox. */
@Component
class OutboxRelay {

  private final KafkaRelay relay;

  OutboxRelay(KafkaTopic eventsTopic, OutboxPublisher publisher) {
    this.relay = new KafkaRelay("events", eventsTopic, publisher::publishBatch);
  }

  void drain() {
    relay.drain();
  }
}
