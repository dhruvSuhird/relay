package dev.relay.delivery;

import com.fasterxml.jackson.annotation.JsonRawValue;
import dev.relay.common.crypto.SecretDecryptionException;
import dev.relay.endpoint.DeliveryTarget;
import dev.relay.endpoint.EndpointDirectory;
import dev.relay.ingest.EventContent;
import dev.relay.ingest.EventReader;
import dev.relay.ratelimit.RateLimiter;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Sends one delivery: claim it, sign it, send it, record what happened. */
@Component
class DeliveryWorker {

  private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

  private final DeliveryStore deliveries;
  private final EndpointDirectory endpoints;
  private final EventReader events;
  private final WebhookSender sender;
  private final RateLimiter limiter;
  private final JsonMapper json;
  private final Clock clock;

  DeliveryWorker(
      DeliveryStore deliveries,
      EndpointDirectory endpoints,
      EventReader events,
      WebhookSender sender,
      RateLimiter limiter,
      JsonMapper json,
      Clock clock) {
    this.deliveries = deliveries;
    this.endpoints = endpoints;
    this.events = events;
    this.sender = sender;
    this.limiter = limiter;
    this.json = json;
    this.clock = clock;
  }

  /**
   * Claims a delivery if it may be sent now. The claim is saved before this returns.
   *
   * @return what is left to do, which takes as long as the subscriber needs; empty if nothing is
   */
  Optional<Runnable> prepare(DeliveryMessage message) {
    if (!limiter.allowDelivery(message.tenantId())) {
      deliveries.postpone(message.deliveryId());
      return Optional.empty();
    }
    return deliveries.claim(message.deliveryId()).map(claim -> () -> process(claim));
  }

  private void process(Claim claim) {
    // Looked up now rather than at fan-out, so a changed URL or a pause takes effect at once.
    Optional<DeliveryTarget> target;
    try {
      target = endpoints.findTarget(claim.endpointId());
    } catch (SecretDecryptionException e) {
      log.error("Can't read the signing secret of endpoint {}", claim.endpointId(), e);
      deliveries.finish(
          claim, new SendResult(null, "Relay could not read the endpoint's signing secret", 0L));
      return;
    }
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
