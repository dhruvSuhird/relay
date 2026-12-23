package dev.relay.delivery;

import dev.relay.common.messaging.MessageReader;
import dev.relay.common.messaging.Topics;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

@Component
class DeliveryListener {

  private final DeliveryWorker worker;
  private final MessageReader messages;

  DeliveryListener(DeliveryWorker worker, MessageReader messages) {
    this.worker = worker;
    this.messages = messages;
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
  void onDelivery(@Payload(required = false) String message) {
    worker.process(messages.read(message, DeliveryMessage.class).deliveryId());
  }
}
