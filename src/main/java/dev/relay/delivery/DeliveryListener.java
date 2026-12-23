package dev.relay.delivery;

import dev.relay.common.messaging.Topics;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class DeliveryListener {

  private final DeliveryWorker worker;
  private final JsonMapper json;

  DeliveryListener(DeliveryWorker worker, JsonMapper json) {
    this.worker = worker;
    this.json = json;
  }

  /**
   * Fetches only 10 messages at a time. Kafka gives a consumer's work to another one if it doesn't
   * ask for more within 5 minutes, and 10 sends take under 2 minutes even if all time out.
   */
  @KafkaListener(
      topics = Topics.DELIVERIES,
      groupId = "relay-delivery",
      concurrency = "${relay.kafka.deliveries-partitions}",
      properties = "max.poll.records=10")
  void onDelivery(String message) {
    worker.process(json.readValue(message, DeliveryMessage.class).deliveryId());
  }
}
