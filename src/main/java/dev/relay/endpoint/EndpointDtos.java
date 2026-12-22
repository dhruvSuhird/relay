package dev.relay.endpoint;

import dev.relay.common.web.EventType;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response bodies for endpoints. */
final class EndpointDtos {

  private static final int MAX_URL_LENGTH = 2048;
  private static final int MAX_EVENT_TYPES = 50;

  private EndpointDtos() {}

  record CreateEndpointRequest(
      @NotNull @Size(max = MAX_URL_LENGTH) String url,
      @NotNull @Size(min = 1, max = MAX_EVENT_TYPES) List<@EventType String> eventTypes) {}

  record UpdateEndpointRequest(
      @Size(max = MAX_URL_LENGTH) String url,
      @Size(min = 1, max = MAX_EVENT_TYPES) List<@EventType String> eventTypes,
      RequestedStatus status) {}

  /** The statuses a tenant may set. FAILING is missing because only Relay decides that. */
  enum RequestedStatus {
    ACTIVE,
    PAUSED;

    EndpointStatus toStatus() {
      return EndpointStatus.valueOf(name());
    }
  }

  record EndpointResponse(
      UUID id,
      String url,
      List<String> eventTypes,
      EndpointStatus status,
      Instant createdAt,
      Instant updatedAt) {

    static EndpointResponse of(Endpoint endpoint) {
      return new EndpointResponse(
          endpoint.getId(),
          endpoint.getUrl(),
          endpoint.getEventTypes(),
          endpoint.getStatus(),
          endpoint.getCreatedAt(),
          endpoint.getUpdatedAt());
    }
  }

  /** The only response that contains the signing secret. */
  record CreatedEndpointResponse(
      UUID id,
      String url,
      List<String> eventTypes,
      EndpointStatus status,
      Instant createdAt,
      Instant updatedAt,
      String signingSecret) {

    static CreatedEndpointResponse of(CreatedEndpoint created) {
      Endpoint endpoint = created.endpoint();
      return new CreatedEndpointResponse(
          endpoint.getId(),
          endpoint.getUrl(),
          endpoint.getEventTypes(),
          endpoint.getStatus(),
          endpoint.getCreatedAt(),
          endpoint.getUpdatedAt(),
          created.signingSecret());
    }

    @Override
    public String toString() {
      return "CreatedEndpointResponse[id=" + id + "]";
    }
  }
}
