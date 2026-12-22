package dev.relay.tenant;

import dev.relay.common.web.PageQuery;
import dev.relay.common.web.PageResponse;
import dev.relay.tenant.TenantDtos.CreateTenantRequest;
import dev.relay.tenant.TenantDtos.CreatedApiKeyResponse;
import dev.relay.tenant.TenantDtos.CreatedTenantResponse;
import dev.relay.tenant.TenantDtos.TenantResponse;
import dev.relay.tenant.TenantDtos.UpdateTenantRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
// "produces" refuses other formats before anything is saved, not after.
@RequestMapping(path = "/admin/tenants", produces = MediaType.APPLICATION_JSON_VALUE)
class TenantController {

  private final TenantService tenants;

  TenantController(TenantService tenants) {
    this.tenants = tenants;
  }

  @PostMapping
  ResponseEntity<CreatedTenantResponse> create(@Valid @RequestBody CreateTenantRequest request) {
    CreatedApiKey created = tenants.create(request.name());
    TenantResponse tenant = TenantResponse.of(created.apiKey().getTenant());
    return ResponseEntity.created(URI.create("/admin/tenants/" + tenant.id()))
        .body(new CreatedTenantResponse(tenant, CreatedApiKeyResponse.of(created)));
  }

  @GetMapping
  PageResponse<TenantResponse> list(@Valid PageQuery query) {
    return PageResponse.of(tenants.list(query.newestFirst()), TenantResponse::of);
  }

  @GetMapping("/{id}")
  TenantResponse get(@PathVariable UUID id) {
    return TenantResponse.of(tenants.get(id));
  }

  @PatchMapping("/{id}")
  TenantResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateTenantRequest request) {
    return TenantResponse.of(tenants.update(id, request.name(), request.status()));
  }
}
