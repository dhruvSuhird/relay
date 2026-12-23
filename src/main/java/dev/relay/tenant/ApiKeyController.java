package dev.relay.tenant;

import dev.relay.common.security.TenantPrincipal;
import dev.relay.common.web.PageQuery;
import dev.relay.common.web.PageResponse;
import dev.relay.tenant.TenantDtos.ApiKeyResponse;
import dev.relay.tenant.TenantDtos.CreateApiKeyRequest;
import dev.relay.tenant.TenantDtos.CreatedApiKeyResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
// "produces" refuses other formats before anything is saved, not after.
@RequestMapping(path = "/v1/api-keys", produces = MediaType.APPLICATION_JSON_VALUE)
class ApiKeyController {

  private final ApiKeyService apiKeys;

  ApiKeyController(ApiKeyService apiKeys) {
    this.apiKeys = apiKeys;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  CreatedApiKeyResponse create(
      @AuthenticationPrincipal TenantPrincipal caller,
      @Valid @RequestBody CreateApiKeyRequest request) {
    return CreatedApiKeyResponse.of(
        apiKeys.create(caller.tenantId(), request.name(), request.role()));
  }

  @GetMapping
  PageResponse<ApiKeyResponse> list(
      @AuthenticationPrincipal TenantPrincipal caller, @Valid PageQuery query) {
    return PageResponse.of(
        apiKeys.list(caller.tenantId(), query.newestFirst()), ApiKeyResponse::of);
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void revoke(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
    apiKeys.revoke(caller.tenantId(), id);
  }
}
