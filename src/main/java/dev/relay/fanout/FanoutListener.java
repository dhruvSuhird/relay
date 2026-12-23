package dev.relay.fanout;

import dev.relay.common.messaging.Topics;
import dev.relay.delivery.DeliveryQueue;
import dev.relay.endpoint.EndpointDirectory;
import dev.relay.ingest.EventMessage;
import java.util.List;
import java.util.UUID;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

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
  private final JsonMapper json;

  FanoutListener(EndpointDirectory endpoints, DeliveryQueue deliveries, JsonMapper json) {
    this.endpoints = endpoints;
    this.deliveries = deliveries;
    this.json = json;
  }

  @KafkaListener(
      topics = Topics.EVENTS,
      groupId = "relay-fanout",
      concurrency = "${relay.kafka.events-partitions}")
  void onEvent(String message) {
    EventMessage event = json.readValue(message, EventMessage.class);
    List<UUID> subscribers = endpoints.findSubscribers(event.tenantId(), event.type());
    if (!subscribers.isEmpty()) {
      deliveries.enqueue(event.tenantId(), event.eventId(), subscribers);
    }
  }
}
