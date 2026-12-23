package dev.relay.delivery;

import dev.relay.common.security.TenantPrincipal;
import dev.relay.common.web.PageQuery;
import dev.relay.common.web.PageResponse;
import dev.relay.delivery.DeliveryRepository.AttemptView;
import dev.relay.delivery.DeliveryRepository.DeliveryView;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/v1/deliveries", produces = MediaType.APPLICATION_JSON_VALUE)
class DeliveryController {

  private final DeliveryService deliveries;

  DeliveryController(DeliveryService deliveries) {
    this.deliveries = deliveries;
  }

  record AttemptsResponse(List<AttemptView> items) {}

  @GetMapping
  PageResponse<DeliveryView> list(
      @AuthenticationPrincipal TenantPrincipal caller,
      @RequestParam(required = false) DeliveryStatus status,
      @Valid PageQuery query) {
    return PageResponse.of(
        deliveries.list(caller.tenantId(), status, query.newestFirst()), Function.identity());
  }

  @GetMapping("/{id}/attempts")
  AttemptsResponse attempts(
      @AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
    return new AttemptsResponse(deliveries.attempts(caller.tenantId(), id));
  }

  @PostMapping("/{id}/replay")
  @ResponseStatus(HttpStatus.ACCEPTED)
  DeliveryView replay(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
    return deliveries.replay(caller.tenantId(), id);
  }
}
