package dev.relay.ingest;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class OutboxRepository {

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
}
