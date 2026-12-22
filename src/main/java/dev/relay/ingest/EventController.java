package dev.relay.ingest;

import dev.relay.common.security.TenantPrincipal;
import dev.relay.ingest.EventDtos.EventResponse;
import dev.relay.ingest.EventDtos.SendEventRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
// "produces" refuses other formats before anything is saved, not after.
@RequestMapping(path = "/v1/events", produces = MediaType.APPLICATION_JSON_VALUE)
class EventController {

  private final EventService events;

  EventController(EventService events) {
    this.events = events;
  }

  /** Answers 202, not 201: the event is safely stored, but delivery happens later. */
  @PostMapping
  ResponseEntity<EventResponse> send(
      @AuthenticationPrincipal TenantPrincipal caller,
      @RequestHeader(name = "Idempotency-Key")
          @Pattern(
              regexp = "(?=.*\\S)[\\x20-\\x7E]{1,255}",
              message = "must be 1 to 255 printable ASCII characters")
          String idempotencyKey,
      @Valid @RequestBody SendEventRequest request) {
    AcceptedEvent event =
        events.accept(caller.tenantId(), idempotencyKey, request.type(), request.payload());
    ResponseEntity.BodyBuilder response = ResponseEntity.accepted();
    if (event.replayed()) {
      response.header("Idempotency-Replayed", "true");
    }
    return response.body(EventResponse.of(event));
  }
}
