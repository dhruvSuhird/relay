package dev.relay.ingest;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class OutboxRepository {

  /** Any fixed number works, as long as nothing else in this database uses the same one. */
  private static final long RELAY_LOCK = 7_251_190_001L;

  private final JdbcClient jdbc;

  OutboxRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  void add(UUID eventId, Instant now) {
    jdbc.sql("INSERT INTO outbox (event_id, created_at) VALUES (:eventId, :now)")
        .param("eventId", eventId)
        .param("now", now.atOffset(ZoneOffset.UTC))
        .update();
  }

  /** Held until the transaction ends. Postgres releases it by itself if this instance dies. */
  boolean tryLock() {
    return jdbc.sql("SELECT pg_try_advisory_xact_lock(:lock)")
        .param("lock", RELAY_LOCK)
        .query(Boolean.class)
        .single();
  }

  /** Oldest first. The skipped tenants are the ones whose events just failed. */
  List<OutboxRow> findUnpublished(int limit, Set<UUID> skippedTenants) {
    return jdbc.sql(
            """
            SELECT o.id AS outbox_id, e.id AS event_id, e.tenant_id, e.type, e.created_at
            FROM outbox o JOIN events e ON e.id = o.event_id
            WHERE o.published_at IS NULL AND e.tenant_id <> ALL (:skipped)
            ORDER BY o.id
            LIMIT :limit
            """)
        .param("limit", limit)
        .param("skipped", skippedTenants.toArray(UUID[]::new))
        .query((row, n) ->
            new OutboxRow(
                row.getLong("outbox_id"),
                new EventMessage(
                    row.getObject("event_id", UUID.class),
                    row.getObject("tenant_id", UUID.class),
                    row.getString("type"),
                    row.getObject("created_at", OffsetDateTime.class).toInstant())))
        .list();
  }

  /**
   * @param oldestSeconds how long the oldest one has been waiting; 0 if there is none
   */
  record Waiting(double events, double oldestSeconds) {}

  Waiting countWaiting() {
    return jdbc.sql(
            """
            SELECT count(*) AS events,
              coalesce(extract(epoch FROM now() - min(created_at)), 0) AS oldest_seconds
            FROM outbox WHERE published_at IS NULL
            """)
        .query((row, n) -> new Waiting(row.getDouble("events"), row.getDouble("oldest_seconds")))
        .single();
  }

  void markPublished(List<Long> ids, Instant now) {
    if (ids.isEmpty()) {
      return;
    }
    jdbc.sql("UPDATE outbox SET published_at = :now WHERE id IN (:ids)")
        .param("now", now.atOffset(ZoneOffset.UTC))
        .param("ids", ids)
        .update();
  }

  record OutboxRow(long id, EventMessage message) {}
}
