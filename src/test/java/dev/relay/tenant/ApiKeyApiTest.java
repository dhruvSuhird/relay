package dev.relay.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@ApiTest
class ApiKeyApiTest {

  @Autowired Api api;
  @Autowired JdbcTemplate jdbc;

  @Test
  void createsAnotherWorkingKey() {
    var tenant = api.createTenant();

    var response = createKey(tenant);

    assertThat(response.status()).isEqualTo(201);
    assertThat(response.string("/name")).isEqualTo("CI");
    assertThat(response.string("/role")).isEqualTo("TENANT_OWNER");
    assertThat(api.get(response.string("/key"), "/v1/api-keys").status()).isEqualTo(200);
  }

  @Test
  void refusesAKeyWithoutAName() {
    var tenant = api.createTenant();

    assertThat(api.post(tenant.key(), "/v1/api-keys", "{}").status()).isEqualTo(400);
  }

  @Test
  void savesNothingWhenTheClientCannotReadTheResponse() {
    var tenant = api.createTenant();

    var response =
        api.postAccepting("text/plain", tenant.key(), "/v1/api-keys", "{\"name\": \"CI\"}");

    assertThat(response.status()).isEqualTo(406);
    assertThat(activeKeys(tenant.id())).isEqualTo(1);
  }

  @Test
  void listsOwnKeysWithoutRevealingThem() {
    var tenant = api.createTenant();
    var other = api.createTenant();
    String second = createKey(tenant).string("/key");

    var list = api.get(tenant.key(), "/v1/api-keys");

    assertThat(list.size("/items")).isEqualTo(2);
    assertThat(list.string("/items/1/id")).isEqualTo(tenant.keyId());
    assertThat(list.string("/items/1/prefix")).isEqualTo(tenant.key().substring(4, 16));
    assertThat(list.text()).doesNotContain(tenant.key(), second, other.keyId(), "hash");
  }

  @Test
  void storesOnlyAHashOfTheKey() {
    var tenant = api.createTenant();

    String row =
        jdbc.queryForObject(
            "SELECT k::text FROM api_keys k WHERE tenant_id = ?", String.class, tenant.id());

    assertThat(row).doesNotContain(tenant.key().substring(17));
  }

  @Test
  void aRevokedKeyStopsWorking() {
    var tenant = api.createTenant();
    var second = createKey(tenant);

    assertThat(api.delete(tenant.key(), "/v1/api-keys/" + second.string("/id")).status())
        .isEqualTo(204);

    assertThat(api.get(second.string("/key"), "/v1/api-keys").status()).isEqualTo(401);
    assertThat(api.get(tenant.key(), "/v1/api-keys").status()).isEqualTo(200);
  }

  @Test
  void revokingTwiceIsHarmless() {
    var tenant = api.createTenant();
    String path = "/v1/api-keys/" + createKey(tenant).string("/id");

    assertThat(api.delete(tenant.key(), path).status()).isEqualTo(204);
    assertThat(api.delete(tenant.key(), path).status()).isEqualTo(204);
  }

  @Test
  void theLastActiveKeyCannotBeRevoked() {
    var tenant = api.createTenant();

    var response = api.delete(tenant.key(), "/v1/api-keys/" + tenant.keyId());

    assertThat(response.status()).isEqualTo(409);
    assertThat(api.get(tenant.key(), "/v1/api-keys").status()).isEqualTo(200);
  }

  /** A viewer key can't create keys, so the tenant would be locked out. */
  @Test
  void theLastOwnerKeyCannotBeRevokedEvenIfAViewerKeyIsLeft() {
    var tenant = api.createTenant();
    var viewer =
        api.post(tenant.key(), "/v1/api-keys", "{\"name\": \"V\", \"role\": \"TENANT_VIEWER\"}");

    var response = api.delete(tenant.key(), "/v1/api-keys/" + tenant.keyId());

    assertThat(response.status()).isEqualTo(409);
    assertThat(api.delete(tenant.key(), "/v1/api-keys/" + viewer.string("/id")).status())
        .isEqualTo(204);
  }

  @Test
  void refusesAnUnknownRole() {
    var tenant = api.createTenant();

    for (String role : new String[] {"PLATFORM_ADMIN", "tenant_viewer", ""}) {
      String body = "{\"name\": \"CI\", \"role\": \"" + role + "\"}";
      assertThat(api.post(tenant.key(), "/v1/api-keys", body).status()).as(role).isEqualTo(400);
    }
  }

  @Test
  void twoKeysRevokedAtOnceStillLeaveOne() throws Exception {
    for (int round = 0; round < 10; round++) {
      var tenant = api.createTenant();
      var second = createKey(tenant);
      var barrier = new CyclicBarrier(2);
      Callable<Integer> revokeFirst =
          () -> {
            barrier.await();
            return api.delete(tenant.key(), "/v1/api-keys/" + tenant.keyId()).status();
          };
      Callable<Integer> revokeSecond =
          () -> {
            barrier.await();
            return api.delete(tenant.key(), "/v1/api-keys/" + second.string("/id")).status();
          };

      try (var pool = Executors.newFixedThreadPool(2)) {
        for (Future<Integer> result : pool.invokeAll(List.of(revokeFirst, revokeSecond))) {
          // 401 happens when the caller's own key was revoked before it was checked.
          assertThat(result.get()).isIn(204, 409, 401);
        }
      }

      assertThat(activeKeys(tenant.id())).isEqualTo(1);
    }
  }

  @Test
  void anotherTenantsKeyIsNotFound() {
    var tenant = api.createTenant();
    var other = api.createTenant();
    String othersKeyId = createKey(other).string("/id");

    assertThat(api.delete(tenant.key(), "/v1/api-keys/" + othersKeyId).status()).isEqualTo(404);
    assertThat(activeKeys(other.id())).isEqualTo(2);
  }

  @Test
  void recordsUseAtMostOncePerMinute() {
    var tenant = api.createTenant();
    assertThat(lastUsedAt(tenant)).isNull();

    api.get(tenant.key(), "/v1/api-keys");
    assertThat(lastUsedAt(tenant)).isNotNull();

    Instant recent = setLastUsedAt(tenant, Instant.now().minusSeconds(20));
    api.get(tenant.key(), "/v1/api-keys");
    assertThat(lastUsedAt(tenant)).isEqualTo(recent);

    Instant old = setLastUsedAt(tenant, Instant.now().minusSeconds(120));
    api.get(tenant.key(), "/v1/api-keys");
    assertThat(lastUsedAt(tenant)).isAfter(old);
  }

  private Api.Response createKey(Api.Tenant tenant) {
    return api.post(tenant.key(), "/v1/api-keys", "{\"name\": \"CI\"}");
  }

  private int activeKeys(UUID tenantId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM api_keys WHERE tenant_id = ? AND revoked_at IS NULL",
        Integer.class,
        tenantId);
  }

  private Instant lastUsedAt(Api.Tenant tenant) {
    var value =
        jdbc.queryForObject(
            "SELECT last_used_at FROM api_keys WHERE id = ?",
            OffsetDateTime.class,
            UUID.fromString(tenant.keyId()));
    return value == null ? null : value.toInstant();
  }

  private Instant setLastUsedAt(Api.Tenant tenant, Instant time) {
    jdbc.update(
        "UPDATE api_keys SET last_used_at = ? WHERE id = ?",
        time.atOffset(ZoneOffset.UTC),
        UUID.fromString(tenant.keyId()));
    return lastUsedAt(tenant);
  }
}
