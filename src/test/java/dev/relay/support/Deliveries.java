package dev.relay.support;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

/** Puts deliveries into the state that a test needs. */
@TestComponent
public class Deliveries {

  private final JdbcTemplate jdbc;

  Deliveries(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** A new event that is waiting to be sent to the endpoint. */
  public UUID add(Api.Tenant tenant, Subscribers.Endpoint endpoint) {
    return add(tenant, endpoint, 1).getFirst();
  }

  public List<UUID> add(Api.Tenant tenant, Subscribers.Endpoint endpoint, int count) {
    List<UUID> ids = Stream.generate(UUID::randomUUID).limit(count).toList();
    // The event gets the same ID as its delivery, which keeps the two lists in step.
    jdbc.batchUpdate(
        """
        INSERT INTO events (id, tenant_id, type, payload, idempotency_key, created_at)
        VALUES (?, ?, 'order.created', '{"orderId": 42}', ?, now())
        """,
        ids.stream().map(id -> new Object[] {id, tenant.id(), id.toString()}).toList());
    jdbc.batchUpdate(
        """
        INSERT INTO deliveries
          (id, tenant_id, event_id, endpoint_id, status, created_at, updated_at)
        VALUES (?, ?, ?, ?, 'PENDING', now(), now())
        """,
        ids.stream().map(id -> new Object[] {id, tenant.id(), id, endpoint.id()}).toList());
    return ids;
  }

  public void setAttempts(UUID id, int count) {
    jdbc.update("UPDATE deliveries SET attempt_count = ? WHERE id = ?", count, id);
  }

  /** Failed earlier, with its next attempt this far in the future. */
  public void scheduleRetry(UUID id, Duration fromNow) {
    jdbc.update(
        """
        UPDATE deliveries SET status = 'RETRY_SCHEDULED',
          next_retry_at = now() + make_interval(secs => ?)
        WHERE id = ?
        """,
        fromNow.toSeconds(),
        id);
  }

  /** As if a worker had taken it this long ago and not finished yet. */
  public void claim(UUID id, Duration ago) {
    jdbc.update(
        """
        UPDATE deliveries SET status = 'IN_FLIGHT', claimed_at = now() - make_interval(secs => ?)
        WHERE id = ?
        """,
        ago.toSeconds(),
        id);
  }

  public void kill(UUID id) {
    jdbc.update(
        """
        UPDATE deliveries SET status = 'DEAD', attempt_count = 10, last_status_code = 503,
          last_error = 'The endpoint answered 503' WHERE id = ?
        """,
        id);
  }

  public String status(UUID id) {
    return jdbc.queryForObject("SELECT status FROM deliveries WHERE id = ?", String.class, id);
  }

  public int attempts(UUID id) {
    return jdbc.queryForObject(
        "SELECT attempt_count FROM deliveries WHERE id = ?", Integer.class, id);
  }
}
