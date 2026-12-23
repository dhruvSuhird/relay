package dev.relay.delivery;

import com.fasterxml.jackson.annotation.JsonRawValue;
import dev.relay.endpoint.DeliveryTarget;
import dev.relay.endpoint.EndpointDirectory;
import dev.relay.ingest.EventContent;
import dev.relay.ingest.EventReader;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Sends one delivery: claim it, sign it, send it, record what happened. */
@Component
class DeliveryWorker {

  private final DeliveryStore deliveries;
  private final EndpointDirectory endpoints;
  private final EventReader events;
  private final WebhookSender sender;
  private final JsonMapper json;
  private final Clock clock;

  DeliveryWorker(
      DeliveryStore deliveries,
      EndpointDirectory endpoints,
      EventReader events,
      WebhookSender sender,
      JsonMapper json,
      Clock clock) {
    this.deliveries = deliveries;
    this.endpoints = endpoints;
    this.events = events;
    this.sender = sender;
    this.json = json;
    this.clock = clock;
  }

  void process(UUID deliveryId) {
    Claim claim = deliveries.claim(deliveryId).orElse(null);
    if (claim == null) {
      return;
    }
    // Looked up now rather than at fan-out, so a changed URL or a pause takes effect at once.
    Optional<DeliveryTarget> target = endpoints.findTarget(claim.endpointId());
    if (target.isEmpty()) {
      deliveries.abandon(claim, "The endpoint was paused or deleted before sending");
      return;
    }
    deliveries.finish(claim, send(target.get(), events.read(claim.eventId())));
  }

  private SendResult send(DeliveryTarget target, EventContent event) {
    byte[] body =
        json.writeValueAsBytes(
            new WebhookBody(event.id(), event.type(), event.createdAt(), event.payload()));
    long timestamp = clock.instant().getEpochSecond();
    Map<String, String> headers =
        Map.of(
            "Content-Type", "application/json",
            "User-Agent", "Relay/1",
            "Relay-Event-Id", event.id().toString(),
            "Relay-Timestamp", String.valueOf(timestamp),
            "Relay-Signature", WebhookSigner.sign(target.signingSecret(), timestamp, body));
    return sender.send(target.url(), headers, body);
  }

  /** The payload is already JSON text, so it is inserted as is rather than parsed again. */
  private record WebhookBody(
      UUID id, String type, Instant createdAt, @JsonRawValue String payload) {}
}
