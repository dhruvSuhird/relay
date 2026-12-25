package dev.relay.diagnosis;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class DiagnosisRepository {

  /** Any number will do, as long as nothing else in Relay uses it. */
  private static final long LOCK = 7_301_001L;

  private final JdbcClient jdbc;
  private final JsonMapper json;

  DiagnosisRepository(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  record Previous(DiagnosisStatus status, Evidence evidence, Instant createdAt) {}

  Optional<Previous> findNewest(UUID endpointId) {
    return jdbc.sql(
            """
            SELECT status, evidence, created_at FROM diagnoses
            WHERE endpoint_id = :endpointId ORDER BY created_at DESC LIMIT 1
            """)
        .param("endpointId", endpointId)
        .query((row, n) ->
            new Previous(
                DiagnosisStatus.valueOf(row.getString("status")),
                evidence(row),
                instant(row, "created_at")))
        .optional();
  }

  /**
   * Until the end of the transaction, no other instance can add a request. Otherwise two could both
   * see that there is room for one more.
   */
  void lockForAdding() {
    jdbc.sql("SELECT pg_advisory_xact_lock(:lock)")
        .param("lock", LOCK)
        .query((row, n) -> true)
        .single();
  }

  record Used(int byTenant, int total) {}

  Used countSince(Instant time, UUID tenantId) {
    return jdbc.sql(
            """
            SELECT count(*) FILTER (WHERE tenant_id = :tenantId) AS by_tenant, count(*) AS total
            FROM diagnoses WHERE created_at > :time AND status <> 'REFUSED'
            """)
        .param("tenantId", tenantId)
        .param("time", utc(time))
        .query((row, n) -> new Used(row.getInt("by_tenant"), row.getInt("total")))
        .single();
  }

  /**
   * @param status WAITING is due at once
   */
  void add(
      UUID id,
      UUID tenantId,
      UUID endpointId,
      DiagnosisStatus status,
      Evidence evidence,
      Instant now) {
    jdbc.sql(
            """
            INSERT INTO diagnoses
              (id, tenant_id, endpoint_id, status, evidence, next_try_at, created_at)
            VALUES (:id, :tenantId, :endpointId, :status, CAST(:evidence AS jsonb),
              CASE WHEN :status = 'WAITING' THEN CAST(:now AS timestamptz) END, :now)
            """)
        .param("id", id)
        .param("tenantId", tenantId)
        .param("endpointId", endpointId)
        .param("status", status.name())
        .param("evidence", json.writeValueAsString(evidence))
        .param("now", utc(now))
        .update();
  }

  /**
   * @param tries including the one that is about to start
   */
  record Claimed(UUID id, UUID tenantId, UUID endpointId, Evidence evidence, int tries) {}

  /**
   * Takes a request that is due and already sets the time of the next try. So nothing has to be
   * locked while waiting for Google, and if this instance dies, another one tries again.
   */
  Optional<Claimed> claimDue(Instant now, Duration firstPause) {
    return jdbc.sql(
            """
            UPDATE diagnoses SET tries = tries + 1,
              next_try_at = CAST(:now AS timestamptz) + make_interval(secs => :pause * 5 ^ tries)
            WHERE id = (
              SELECT id FROM diagnoses WHERE status = 'WAITING' AND next_try_at <= :now
              ORDER BY next_try_at LIMIT 1 FOR UPDATE SKIP LOCKED)
            RETURNING id, tenant_id, endpoint_id, evidence, tries
            """)
        .param("now", utc(now))
        .param("pause", firstPause.toSeconds())
        .query((row, n) ->
            new Claimed(
                row.getObject("id", UUID.class),
                row.getObject("tenant_id", UUID.class),
                row.getObject("endpoint_id", UUID.class),
                evidence(row),
                row.getInt("tries")))
        .optional();
  }

  /**
   * @return false if another instance has taken over in the meantime
   */
  boolean finish(Claimed claimed, Answer answer, String model) {
    return jdbc.sql(
                """
                UPDATE diagnoses SET status = 'DONE', next_try_at = NULL, summary = :summary,
                  likely_cause = :likelyCause, next_steps = :nextSteps, model = :model
                WHERE id = :id AND status = 'WAITING' AND tries = :tries
                """)
            .param("summary", answer.summary())
            .param("likelyCause", answer.likelyCause())
            .param("nextSteps", answer.nextSteps().toArray(String[]::new))
            .param("model", model)
            .param("id", claimed.id())
            .param("tries", claimed.tries())
            .update()
        == 1;
  }

  boolean giveUp(Claimed claimed) {
    return jdbc.sql(
                """
                UPDATE diagnoses SET status = 'FAILED', next_try_at = NULL
                WHERE id = :id AND status = 'WAITING' AND tries = :tries
                """)
            .param("id", claimed.id())
            .param("tries", claimed.tries())
            .update()
        == 1;
  }

  record Finished(Answer answer, Evidence evidence, String model, Instant createdAt) {}

  Optional<Finished> findNewestAnswer(UUID endpointId) {
    return jdbc.sql(
            """
            SELECT * FROM diagnoses WHERE endpoint_id = :endpointId AND status = 'DONE'
            ORDER BY created_at DESC LIMIT 1
            """)
        .param("endpointId", endpointId)
        .query((row, n) ->
            new Finished(
                new Answer(
                    row.getString("summary"),
                    row.getString("likely_cause"),
                    texts(row.getArray("next_steps"))),
                evidence(row),
                row.getString("model"),
                instant(row, "created_at")))
        .optional();
  }

  private Evidence evidence(ResultSet row) throws SQLException {
    return json.readValue(row.getString("evidence"), Evidence.class);
  }

  private static List<String> texts(Array array) throws SQLException {
    return List.of((String[]) array.getArray());
  }

  private static Instant instant(ResultSet row, String column) throws SQLException {
    return row.getObject(column, OffsetDateTime.class).toInstant();
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
