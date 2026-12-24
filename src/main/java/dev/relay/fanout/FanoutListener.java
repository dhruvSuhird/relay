package dev.relay.fanout;

import dev.relay.common.logging.LogContext;
import dev.relay.common.messaging.MessageReader;
import dev.relay.common.messaging.Topics;
import dev.relay.delivery.DeliveryQueue;
import dev.relay.endpoint.EndpointDirectory;
import dev.relay.ingest.EventMessage;
import java.util.List;
import java.util.UUID;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

/**
 * Turns one event into one delivery per subscribed endpoint.
 *
 * <p>There is no outbox here. Kafka keeps the event until this method returns, so after a crash the
 * event is simply read again, and {@link DeliveryQueue} ignores what was already done.
 */
@Component
class FanoutListener {

  private final EndpointDirectory endpoints;
  private final DeliveryQueue deliveries;
  private final MessageReader messages;

  FanoutListener(EndpointDirectory endpoints, DeliveryQueue deliveries, MessageReader messages) {
    this.endpoints = endpoints;
    this.deliveries = deliveries;
    this.messages = messages;
  }

  @KafkaListener(
      topics = Topics.EVENTS,
      groupId = "relay-fanout",
      concurrency = "${relay.kafka.events-partitions}")
  void onEvent(@Payload(required = false) String message) {
    EventMessage event = messages.read(message, EventMessage.class);
    // Stays open for the error handler. KafkaListenerConfig clears it after each message.
    LogContext.open().tenant(event.tenantId()).event(event.eventId());
    List<UUID> subscribers = endpoints.findSubscribers(event.tenantId(), event.type());
    // Called even without subscribers: an earlier try may have saved deliveries but not sent them.
    deliveries.enqueue(event.tenantId(), event.eventId(), subscribers);
  }
}
