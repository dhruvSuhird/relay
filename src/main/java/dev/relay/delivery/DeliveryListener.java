package dev.relay.delivery;

import dev.relay.common.messaging.MessageReader;
import dev.relay.common.messaging.Topics;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

@Component
class DeliveryListener {

  private final DeliveryDispatcher dispatcher;
  private final MessageReader messages;

  DeliveryListener(DeliveryDispatcher dispatcher, MessageReader messages) {
    this.dispatcher = dispatcher;
    this.messages = messages;
  }

  /**
   * Fetches only 10 messages at a time. Kafka gives a consumer's work to another one if it doesn't
   * ask for more within 5 minutes, and each message may have to wait for a free slot.
   */
  @KafkaListener(
      topics = Topics.DELIVERIES,
      groupId = "relay-delivery",
      concurrency = "${relay.kafka.deliveries-partitions}",
      properties = "max.poll.records=10")
  void onDelivery(@Payload(required = false) String message) {
    DeliveryMessage delivery = messages.read(message, DeliveryMessage.class);
    // Stays open for the error handler. KafkaListenerConfig clears it after each message.
    delivery.logContext();
    dispatcher.dispatch(delivery);
  }
}
