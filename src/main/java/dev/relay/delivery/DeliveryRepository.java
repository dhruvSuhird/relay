package dev.relay.delivery;

import dev.relay.common.persistence.UuidV7;
import dev.relay.delivery.DeliveryQueue.Targets;
import dev.relay.delivery.RecentAttempts.Attempt;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Single statements. {@link DeliveryStore} combines them into transactions. */
@Repository
class DeliveryRepository {

  private final JdbcClient jdbc;

  DeliveryRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * One statement, so either every delivery is saved or none is. The fixed order keeps two
   * instances that handle the same events from waiting for each other.
   */
  void insertMissing(List<Targets> events, Instant now) {
    List<DeliveryMessage> rows =
        events.stream()
            .flatMap(event ->
                event.endpointIds().stream()
                    .map(endpoint ->
                        new DeliveryMessage(
                            UuidV7.at(now), event.tenantId(), event.eventId(), endpoint)))
            .toList();
    jdbc.sql(
            """
            INSERT INTO deliveries
              (id, tenant_id, event_id, endpoint_id, status, created_at, updated_at)
            SELECT id, tenant_id, event_id, endpoint_id, 'PENDING', :now, :now
            FROM unnest(:ids, :tenantIds, :eventIds, :endpointIds)
              AS new (id, tenant_id, event_id, endpoint_id)
            ORDER BY event_id, endpoint_id
            ON CONFLICT (event_id, endpoint_id) DO NOTHING
            """)
        .param("ids", uuids(rows, DeliveryMessage::deliveryId))
        .param("tenantIds", uuids(rows, DeliveryMessage::tenantId))
        .param("eventIds", uuids(rows, DeliveryMessage::eventId))
        .param("endpointIds", uuids(rows, DeliveryMessage::endpointId))
        .param("now", utc(now))
        .update();
  }

  /** In the order of the events. */
  List<DeliveryMessage> findPending(List<Targets> events) {
    return jdbc.sql(
            """
            SELECT id, tenant_id, event_id, endpoint_id FROM deliveries
            WHERE event_id = ANY (:eventIds) AND status = 'PENDING'
            ORDER BY event_id
            """)
        .param("eventIds", uuids(events, Targets::eventId))
        .query((row, n) ->
            new DeliveryMessage(
                uuid(row, "id"),
                uuid(row, "tenant_id"),
                uuid(row, "event_id"),
                uuid(row, "endpoint_id")))
        .list();
  }

  private static <T> UUID[] uuids(List<T> rows, Function<T, UUID> id) {
    return rows.stream().map(id).toArray(UUID[]::new);
  }

  /**
   * @param attemptsThisRound since the delivery was created or last replayed
   */
  record Current(
      DeliveryStatus status,
      UUID eventId,
      UUID endpointId,
      Instant claimedAt,
      int attemptsThisRound,
      boolean replayed) {}

  /** Locks the row, so two workers can't both see it as free. */
  Optional<Current> findAndLock(UUID id) {
    return jdbc.sql(
            """
            SELECT status, event_id, endpoint_id, claimed_at,
              attempt_count - replayed_after AS attempts_this_round, replayed_after > 0 AS replayed
            FROM deliveries
            WHERE id = :id FOR UPDATE
            """)
        .param("id", id)
        .query((row, n) ->
            new Current(
                DeliveryStatus.valueOf(row.getString("status")),
                uuid(row, "event_id"),
                uuid(row, "endpoint_id"),
                instant(row, "claimed_at"),
                row.getInt("attempts_this_round"),
                row.getBoolean("replayed")))
        .optional();
  }

  void markClaimed(UUID id, Instant now) {
    jdbc.sql(
            """
            UPDATE deliveries SET status = 'IN_FLIGHT', claimed_at = :now, updated_at = :now
            WHERE id = :id
            """)
        .param("id", id)
        .param("now", utc(now))
        .update();
  }

  /** The caller holds the row's lock and has checked that it is waiting. */
  void postpone(UUID id, Instant until, Instant now) {
    jdbc.sql(
            """
            UPDATE deliveries
            SET status = 'RETRY_SCHEDULED', next_retry_at = :until, updated_at = :now
            WHERE id = :id
            """)
        .param("until", utc(until))
        .param("now", utc(now))
        .param("id", id)
        .update();
  }

  record LostClaim(
      UUID deliveryId,
      UUID tenantId,
      UUID eventId,
      UUID endpointId,
      Instant claimedAt,
      int attemptsThisRound) {}

  /** Locks the rows and skips those that another instance has locked, instead of waiting. */
  List<LostClaim> lockExpiredClaims(Instant claimedBefore, int limit) {
    return jdbc.sql(
            """
            SELECT id, tenant_id, event_id, endpoint_id, claimed_at,
              attempt_count - replayed_after AS attempts_this_round
            FROM deliveries
            WHERE status = 'IN_FLIGHT' AND claimed_at < :claimedBefore
            ORDER BY claimed_at LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """)
        .param("claimedBefore", utc(claimedBefore))
        .param("limit", limit)
        .query((row, n) ->
            new LostClaim(
                uuid(row, "id"),
                uuid(row, "tenant_id"),
                uuid(row, "event_id"),
                uuid(row, "endpoint_id"),
                instant(row, "claimed_at"),
                row.getInt("attempts_this_round")))
        .list();
  }

  /** Ends an attempt. The caller holds the row's lock. */
  void release(
      UUID id, DeliveryStatus status, SendResult result, Instant nextRetryAt, Instant now) {
    jdbc.sql(
            """
            UPDATE deliveries
            SET status = :status, claimed_at = NULL, last_status_code = :statusCode,
                last_error = :error, next_retry_at = :nextRetryAt, updated_at = :now
            WHERE id = :id
            """)
        .param("status", status.name())
        .param("statusCode", result.statusCode())
        .param("error", result.error())
        .param(
            "nextRetryAt",
            nextRetryAt == null ? null : utc(nextRetryAt),
            Types.TIMESTAMP_WITH_TIMEZONE)
        .param("now", utc(now))
        .param("id", id)
        .update();
  }

  /** Locks the rows and skips those that another instance has locked, instead of waiting. */
  List<DeliveryMessage> lockDueRetries(
      Instant now, int limit, Set<UUID> skippedEndpoints, Set<UUID> skippedTenants) {
    return jdbc.sql(
            """
            SELECT id, tenant_id, event_id, endpoint_id FROM deliveries
            WHERE status = 'RETRY_SCHEDULED' AND next_retry_at <= :now
              AND endpoint_id <> ALL (:skippedEndpoints) AND tenant_id <> ALL (:skippedTenants)
            ORDER BY next_retry_at LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """)
        .param("now", utc(now))
        .param("skippedEndpoints", skippedEndpoints.toArray(UUID[]::new))
        .param("skippedTenants", skippedTenants.toArray(UUID[]::new))
        .param("limit", limit)
        .query((row, n) ->
            new DeliveryMessage(
                uuid(row, "id"),
                uuid(row, "tenant_id"),
                uuid(row, "event_id"),
                uuid(row, "endpoint_id")))
        .list();
  }

  long countDueRetries(Instant now) {
    return jdbc.sql(
            """
            SELECT count(*) FROM deliveries
            WHERE status = 'RETRY_SCHEDULED' AND next_retry_at <= :now
            """)
        .param("now", utc(now))
        .query(Long.class)
        .single();
  }

  void markPending(List<UUID> ids, Instant now) {
    jdbc.sql(
            """
            UPDATE deliveries SET status = 'PENDING', next_retry_at = NULL, updated_at = :now
            WHERE id = ANY (:ids)
            """)
        .param("now", utc(now))
        .param("ids", ids.toArray(UUID[]::new))
        .update();
  }

  /** Locks the rows and skips those that another instance has locked, instead of waiting. */
  List<DeadLetter> lockUnsentDeadLetters(int limit, Set<UUID> skippedEndpoints) {
    return jdbc.sql(
            """
            SELECT * FROM deliveries
            WHERE status = 'DEAD' AND dead_letter_sent_at IS NULL
              AND endpoint_id <> ALL (:skipped)
            ORDER BY updated_at LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """)
        .param("skipped", skippedEndpoints.toArray(UUID[]::new))
        .param("limit", limit)
        .query((row, n) ->
            new DeadLetter(
                uuid(row, "id"),
                uuid(row, "tenant_id"),
                uuid(row, "event_id"),
                uuid(row, "endpoint_id"),
                row.getInt("attempt_count"),
                row.getObject("last_status_code", Integer.class),
                row.getString("last_error")))
        .list();
  }

  void markDeadLettersSent(List<UUID> ids, Instant now) {
    jdbc.sql("UPDATE deliveries SET dead_letter_sent_at = :now WHERE id = ANY (:ids)")
        .param("now", utc(now))
        .param("ids", ids.toArray(UUID[]::new))
        .update();
  }

  /**
   * Makes a dead delivery due now, with a new round of attempts.
   *
   * @return false if it isn't dead, for example because someone else has just replayed it
   */
  boolean replay(UUID tenantId, UUID id, Instant now) {
    return jdbc.sql(
                """
                UPDATE deliveries
                SET status = 'RETRY_SCHEDULED', next_retry_at = :now, updated_at = :now,
                    replayed_after = attempt_count, dead_letter_sent_at = NULL
                WHERE id = :id AND tenant_id = :tenantId AND status = 'DEAD'
                """)
            .param("now", utc(now))
            .param("id", id)
            .param("tenantId", tenantId)
            .update()
        == 1;
  }

  /**
   * @return the number of this attempt
   */
  int addAttempt(UUID deliveryId, SendResult result, Instant attemptedAt) {
    return jdbc.sql(
            """
            WITH delivery AS (
              UPDATE deliveries SET attempt_count = attempt_count + 1 WHERE id = :deliveryId
              RETURNING id, endpoint_id, attempt_count)
            INSERT INTO delivery_attempts
              (id, delivery_id, endpoint_id, attempt_number, status_code, latency_ms, error,
               attempted_at)
            SELECT CAST(:id AS uuid), id, endpoint_id, attempt_count, CAST(:statusCode AS int),
              CAST(:latencyMs AS bigint), CAST(:error AS text), CAST(:attemptedAt AS timestamptz)
            FROM delivery
            RETURNING attempt_number
            """)
        .param("id", UuidV7.at(attemptedAt))
        .param("deliveryId", deliveryId)
        .param("statusCode", result.statusCode())
        .param("latencyMs", result.latencyMs())
        .param("error", result.error())
        .param("attemptedAt", utc(attemptedAt))
        .query(Integer.class)
        .single();
  }

  /** The newest first, without those that never reached for the endpoint. */
  List<Attempt> latestAttempts(UUID endpointId, int limit) {
    return jdbc.sql(
            """
            SELECT status_code, error, latency_ms, attempted_at FROM delivery_attempts
            WHERE endpoint_id = :endpointId AND latency_ms IS NOT NULL
            ORDER BY attempted_at DESC LIMIT :limit
            """)
        .param("endpointId", endpointId)
        .param("limit", limit)
        .query((row, n) -> {
          Integer statusCode = row.getObject("status_code", Integer.class);
          String error = row.getString("error");
          return new Attempt(
              statusCode,
              error == null ? null : FailureKind.of(statusCode, error),
              row.getLong("latency_ms"),
              instant(row, "attempted_at"));
        })
        .list();
  }

  boolean succeededSince(UUID endpointId, Instant time) {
    return jdbc.sql(
            """
            SELECT EXISTS (
              SELECT 1 FROM delivery_attempts
              WHERE endpoint_id = :endpointId AND latency_ms IS NOT NULL AND attempted_at > :time
                AND error IS NULL)
            """)
        .param("endpointId", endpointId)
        .param("time", utc(time))
        .query(Boolean.class)
        .single();
  }

  record DeliveryView(
      UUID id,
      UUID eventId,
      UUID endpointId,
      DeliveryStatus status,
      int attemptCount,
      Integer lastStatusCode,
      String lastError,
      Instant nextRetryAt,
      Instant createdAt,
      Instant updatedAt) {}

  /** A null status means all of them. */
  List<DeliveryView> list(UUID tenantId, DeliveryStatus status, int limit, long offset) {
    return jdbc.sql(
            """
            SELECT * FROM deliveries
            WHERE tenant_id = :tenantId AND (CAST(:status AS text) IS NULL OR status = :status)
            ORDER BY id DESC LIMIT :limit OFFSET :offset
            """)
        .param("tenantId", tenantId)
        .param("status", status == null ? null : status.name())
        .param("limit", limit)
        .param("offset", offset)
        .query((row, n) -> view(row))
        .list();
  }

  Optional<DeliveryView> find(UUID tenantId, UUID id) {
    return jdbc.sql("SELECT * FROM deliveries WHERE id = :id AND tenant_id = :tenantId")
        .param("id", id)
        .param("tenantId", tenantId)
        .query((row, n) -> view(row))
        .optional();
  }

  long count(UUID tenantId, DeliveryStatus status) {
    return jdbc.sql(
            """
            SELECT count(*) FROM deliveries
            WHERE tenant_id = :tenantId AND (CAST(:status AS text) IS NULL OR status = :status)
            """)
        .param("tenantId", tenantId)
        .param("status", status == null ? null : status.name())
        .query(Long.class)
        .single();
  }

  boolean exists(UUID tenantId, UUID id) {
    return jdbc.sql(
            "SELECT EXISTS (SELECT 1 FROM deliveries WHERE id = :id AND tenant_id = :tenantId)")
        .param("id", id)
        .param("tenantId", tenantId)
        .query(Boolean.class)
        .single();
  }

  record AttemptView(
      int attemptNumber, Integer statusCode, Long latencyMs, String error, Instant attemptedAt) {}

  List<AttemptView> attempts(UUID deliveryId) {
    return jdbc.sql(
            "SELECT * FROM delivery_attempts WHERE delivery_id = :id ORDER BY attempt_number")
        .param("id", deliveryId)
        .query((row, n) ->
            new AttemptView(
                row.getInt("attempt_number"),
                row.getObject("status_code", Integer.class),
                row.getObject("latency_ms", Long.class),
                row.getString("error"),
                instant(row, "attempted_at")))
        .list();
  }

  private static DeliveryView view(ResultSet row) throws SQLException {
    return new DeliveryView(
        uuid(row, "id"),
        uuid(row, "event_id"),
        uuid(row, "endpoint_id"),
        DeliveryStatus.valueOf(row.getString("status")),
        row.getInt("attempt_count"),
        row.getObject("last_status_code", Integer.class),
        row.getString("last_error"),
        instant(row, "next_retry_at"),
        instant(row, "created_at"),
        instant(row, "updated_at"));
  }

  private static UUID uuid(ResultSet row, String column) throws SQLException {
    return row.getObject(column, UUID.class);
  }

  private static Instant instant(ResultSet row, String column) throws SQLException {
    OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
