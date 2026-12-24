package dev.relay.delivery;

import dev.relay.common.messaging.KafkaTopic;
import dev.relay.common.messaging.Topics;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** How other modules ask for an event to be delivered. */
@Service
public class DeliveryQueue {

  /** One event and the endpoints that should get it. */
  public record Targets(UUID tenantId, UUID eventId, List<UUID> endpointIds) {}

  private final DeliveryRepository deliveries;
  private final KafkaTopic topic;
  private final KafkaTemplate<String, String> kafka;
  private final JsonMapper json;
  private final Clock clock;

  DeliveryQueue(
      DeliveryRepository deliveries,
      KafkaTopic deliveriesTopic,
      KafkaTemplate<String, String> kafka,
      JsonMapper json,
      Clock clock) {
    this.deliveries = deliveries;
    this.topic = deliveriesTopic;
    this.kafka = kafka;
    this.json = json;
    this.clock = clock;
  }

  /**
   * Safe to call again with the same events: existing deliveries are kept, and only those that are
   * still waiting are sent to Kafka again, even if their endpoint is no longer in the list. Throws
   * if Kafka didn't confirm all of them.
   *
   * @param events also those without endpoints, because an earlier try may have saved deliveries
   *     but not sent them
   */
  public void enqueue(List<Targets> events) {
    deliveries.insertMissing(events, clock.instant());
    List<DeliveryMessage> pending = deliveries.findPending(events);
    if (pending.isEmpty()) {
      return;
    }
    try {
      topic.ensureExists();
      CompletableFuture<?>[] sends =
          pending.stream().map(this::send).toArray(CompletableFuture[]::new);
      CompletableFuture.allOf(sends).join();
    } catch (RuntimeException e) {
      // The topic may be gone, so look again before the next try.
      topic.forget();
      throw e;
    }
  }

  /** The endpoint ID is the key, so a flood for one endpoint stays in one partition. */
  private CompletableFuture<?> send(DeliveryMessage message) {
    return kafka.send(
        Topics.DELIVERIES, message.endpointId().toString(), json.writeValueAsString(message));
  }
}
