package dev.relay.ingest;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Plain SQL rather than JPA, because the exact statements are what make intake safe. */
@Repository
class EventRepository {

  private final JdbcClient jdbc;

  EventRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Returns false when the tenant already used this key. If another transaction is inserting the
   * same key right now, Postgres waits for it to finish before answering.
   */
  boolean insertIfNew(
      UUID id, UUID tenantId, String idempotencyKey, String type, String payload, Instant now) {
    return jdbc.sql(
                """
                INSERT INTO events (id, tenant_id, type, payload, idempotency_key, created_at)
                VALUES (:id, :tenantId, :type, CAST(:payload AS jsonb), :key, :now)
                ON CONFLICT (tenant_id, idempotency_key) DO NOTHING
                """)
            .param("id", id)
            .param("tenantId", tenantId)
            .param("type", type)
            .param("payload", payload)
            .param("key", idempotencyKey)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update()
        == 1;
  }

  /** Compares as jsonb, so key order and spacing don't count as differences. */
  StoredEvent findByKey(UUID tenantId, String idempotencyKey, String type, String payload) {
    return jdbc.sql(
            """
            SELECT id, type, created_at,
                   type = :type AND payload = CAST(:payload AS jsonb) AS same_content
            FROM events
            WHERE tenant_id = :tenantId AND idempotency_key = :key
            """)
        .param("type", type)
        .param("payload", payload)
        .param("tenantId", tenantId)
        .param("key", idempotencyKey)
        .query((row, n) ->
            new StoredEvent(
                row.getObject("id", UUID.class),
                row.getString("type"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getBoolean("same_content")))
        .single();
  }

  EventContent read(UUID id) {
    return jdbc.sql(
            "SELECT id, type, created_at, payload::text AS payload FROM events WHERE id = :id")
        .param("id", id)
        .query((row, n) ->
            new EventContent(
                row.getObject("id", UUID.class),
                row.getString("type"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getString("payload")))
        .single();
  }

  record StoredEvent(UUID id, String type, Instant createdAt, boolean sameContent) {}
}
