package dev.relay.fanout;

import static java.util.stream.Collectors.toSet;

import dev.relay.common.logging.LogContext;
import dev.relay.common.messaging.KafkaListenerConfig;
import dev.relay.common.messaging.MessageReader;
import dev.relay.common.messaging.Topics;
import dev.relay.delivery.DeliveryQueue;
import dev.relay.endpoint.EndpointDirectory;
import dev.relay.endpoint.EndpointDirectory.EventType;
import dev.relay.ingest.EventMessage;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.BatchListenerFailedException;
import org.springframework.stereotype.Component;

/**
 * Turns each event into one delivery per subscribed endpoint.
 *
 * <p>There is no outbox here. Kafka keeps the event until this method returns, so after a crash the
 * event is simply read again, and {@link DeliveryQueue} ignores what was already done.
 */
@Component
class FanoutListener {

  private static final Logger log = LoggerFactory.getLogger(FanoutListener.class);

  private final EndpointDirectory endpoints;
  private final DeliveryQueue deliveries;
  private final MessageReader messages;

  FanoutListener(EndpointDirectory endpoints, DeliveryQueue deliveries, MessageReader messages) {
    this.endpoints = endpoints;
    this.deliveries = deliveries;
    this.messages = messages;
  }

  /**
   * Takes all events that are waiting, up to 100. Doing them together needs a few round trips to
   * Postgres and Kafka instead of a few per event. A single event doesn't wait for others.
   */
  @KafkaListener(
      topics = Topics.EVENTS,
      groupId = "relay-fanout",
      concurrency = "${relay.kafka.events-partitions}",
      batch = "true",
      containerPostProcessor = KafkaListenerConfig.COMMIT_PER_BATCH,
      properties = "max.poll.records=100")
  void onEvents(List<ConsumerRecord<String, String>> batch) {
    try {
      fanOut(batch.stream().map(this::read).toList());
    } catch (RuntimeException e) {
      // Nothing is lost or doubled by starting over, and only the broken event holds up the queue.
      batch.forEach(this::fanOutAlone);
      log.warn(
          "A batch of {} events failed, but each worked alone. That is slower.", batch.size(), e);
    }
  }

  private void fanOutAlone(ConsumerRecord<String, String> message) {
    // Without try-with-resources, because the error handler needs the IDs after a failure.
    LogContext ids = LogContext.open();
    try {
      EventMessage event = read(message);
      ids.tenant(event.tenantId()).event(event.eventId());
      fanOut(List.of(event));
      ids.close();
    } catch (RuntimeException e) {
      throw new BatchListenerFailedException("Fan-out failed", e, message);
    }
  }

  private void fanOut(List<EventMessage> events) {
    Map<EventType, List<UUID>> subscribers =
        endpoints.findSubscribers(events.stream().map(FanoutListener::type).collect(toSet()));
    deliveries.enqueue(
        events.stream()
            .map(event ->
                new DeliveryQueue.Targets(
                    event.tenantId(),
                    event.eventId(),
                    subscribers.getOrDefault(type(event), List.of())))
            .toList());
  }

  private EventMessage read(ConsumerRecord<String, String> message) {
    return messages.read(message.value(), EventMessage.class);
  }

  private static EventType type(EventMessage event) {
    return new EventType(event.tenantId(), event.type());
  }
}
