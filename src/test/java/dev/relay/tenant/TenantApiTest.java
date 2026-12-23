package dev.relay.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

@ApiTest
class TenantApiTest {

  @Autowired Api api;

  @Test
  void createsATenantWithItsFirstKey() {
    var response = api.post(api.adminToken(), "/admin/tenants", "{\"name\": \"Acme\"}");

    assertThat(response.status()).isEqualTo(201);
    assertThat(response.string("/tenant/name")).isEqualTo("Acme");
    assertThat(response.string("/tenant/status")).isEqualTo("ACTIVE");
    assertThat(response.raw().getHeader("Location"))
        .isEqualTo("/admin/tenants/" + response.string("/tenant/id"));
    assertThat(api.get(response.string("/apiKey/key"), "/v1/api-keys").status()).isEqualTo(200);
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"name\": \"  \"}", "{\"name\": \"a\\u0000b\"}"})
  void refusesAMissingOrInvalidName(String body) {
    var response = api.post(api.adminToken(), "/admin/tenants", body);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.raw().getContentType()).isEqualTo("application/problem+json");
    assertThat(response.string("/errors/0/field")).isEqualTo("name");
  }

  @Test
  void refusesANameOver100Characters() {
    String body = "{\"name\": \"" + "a".repeat(101) + "\"}";

    assertThat(api.post(api.adminToken(), "/admin/tenants", body).status()).isEqualTo(400);
  }

  @Test
  void savesNothingWhenTheClientCannotReadTheResponse() {
    int before = tenantCount();

    var response =
        api.postAccepting("text/plain", api.adminToken(), "/admin/tenants", "{\"name\": \"Acme\"}");

    assertThat(response.status()).isEqualTo(406);
    assertThat(tenantCount()).isEqualTo(before);
  }

  @Test
  void listsNewestFirstInPages() {
    api.createTenant();
    var middle = api.createTenant();
    var newest = api.createTenant();

    var firstPage = api.get(api.adminToken(), "/admin/tenants?page=0&size=1");
    var secondPage = api.get(api.adminToken(), "/admin/tenants?page=1&size=1");

    assertThat(firstPage.size("/items")).isEqualTo(1);
    assertThat(firstPage.string("/items/0/id")).isEqualTo(newest.id().toString());
    assertThat(secondPage.string("/items/0/id")).isEqualTo(middle.id().toString());
    assertThat(firstPage.body().at("/totalItems").asInt()).isGreaterThanOrEqualTo(3);
  }

  @ParameterizedTest
  @ValueSource(strings = {"page=-1", "page=30000000&size=100", "size=0", "size=101", "page=abc"})
  void refusesInvalidPaging(String query) {
    assertThat(api.get(api.adminToken(), "/admin/tenants?" + query).status()).isEqualTo(400);
  }

  @Test
  void renamesWithoutChangingTheStatus() {
    var tenant = api.createTenant();

    var response =
        api.patch(api.adminToken(), "/admin/tenants/" + tenant.id(), "{\"name\": \"Globex\"}");

    assertThat(response.status()).isEqualTo(200);
    var saved = api.get(api.adminToken(), "/admin/tenants/" + tenant.id());
    assertThat(saved.string("/name")).isEqualTo("Globex");
    assertThat(saved.string("/status")).isEqualTo("ACTIVE");
  }

  @Test
  void refusesABlankNewName() {
    var tenant = api.createTenant();

    assertThat(
            api.patch(api.adminToken(), "/admin/tenants/" + tenant.id(), "{\"name\": \" \"}")
                .status())
        .isEqualTo(400);
  }

  @Test
  void suspendingBlocksTheTenantsKeysUntilReactivated() {
    var tenant = api.createTenant();
    String path = "/admin/tenants/" + tenant.id();

    api.patch(api.adminToken(), path, "{\"status\": \"SUSPENDED\"}");
    assertThat(api.get(tenant.key(), "/v1/endpoints").status()).isEqualTo(401);

    api.patch(api.adminToken(), path, "{\"status\": \"ACTIVE\"}");
    assertThat(api.get(tenant.key(), "/v1/endpoints").status()).isEqualTo(200);
  }

  @Test
  void unknownTenantIsNotFound() {
    String path = "/admin/tenants/" + UUID.randomUUID();

    assertThat(api.get(api.adminToken(), path).status()).isEqualTo(404);
    assertThat(api.patch(api.adminToken(), path, "{}").status()).isEqualTo(404);
  }

  @Test
  void malformedIdIsABadRequest() {
    assertThat(api.get(api.adminToken(), "/admin/tenants/123").status()).isEqualTo(400);
  }

  private int tenantCount() {
    return api.get(api.adminToken(), "/admin/tenants").body().at("/totalItems").asInt();
  }
}
