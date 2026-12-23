package dev.relay.endpoint;

import dev.relay.common.security.TenantPrincipal;
import dev.relay.common.web.PageQuery;
import dev.relay.common.web.PageResponse;
import dev.relay.endpoint.EndpointDtos.CreateEndpointRequest;
import dev.relay.endpoint.EndpointDtos.CreatedEndpointResponse;
import dev.relay.endpoint.EndpointDtos.EndpointResponse;
import dev.relay.endpoint.EndpointDtos.RotatedSecretResponse;
import dev.relay.endpoint.EndpointDtos.UpdateEndpointRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
// "produces" refuses other formats before anything is saved, not after.
@RequestMapping(path = "/v1/endpoints", produces = MediaType.APPLICATION_JSON_VALUE)
class EndpointController {

  private final EndpointService endpoints;

  EndpointController(EndpointService endpoints) {
    this.endpoints = endpoints;
  }

  @PostMapping
  ResponseEntity<CreatedEndpointResponse> create(
      @AuthenticationPrincipal TenantPrincipal caller,
      @Valid @RequestBody CreateEndpointRequest request) {
    EndpointWithSecret created =
        endpoints.create(caller.tenantId(), request.url(), request.eventTypes());
    return ResponseEntity.created(URI.create("/v1/endpoints/" + created.endpoint().getId()))
        .body(CreatedEndpointResponse.of(created));
  }

  @GetMapping
  PageResponse<EndpointResponse> list(
      @AuthenticationPrincipal TenantPrincipal caller, @Valid PageQuery query) {
    return PageResponse.of(
        endpoints.list(caller.tenantId(), query.newestFirst()), EndpointResponse::of);
  }

  @GetMapping("/{id}")
  EndpointResponse get(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
    return EndpointResponse.of(endpoints.get(caller.tenantId(), id));
  }

  @PatchMapping("/{id}")
  EndpointResponse update(
      @AuthenticationPrincipal TenantPrincipal caller,
      @PathVariable UUID id,
      @Valid @RequestBody UpdateEndpointRequest request) {
    EndpointStatus status = request.status() == null ? null : request.status().toStatus();
    return EndpointResponse.of(
        endpoints.update(caller.tenantId(), id, request.url(), request.eventTypes(), status));
  }

  @PostMapping("/{id}/rotate-secret")
  RotatedSecretResponse rotateSecret(
      @AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
    return RotatedSecretResponse.of(endpoints.rotateSecret(caller.tenantId(), id));
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void delete(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
    endpoints.delete(caller.tenantId(), id);
  }
}
