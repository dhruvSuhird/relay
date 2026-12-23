-- One event going to one endpoint.
CREATE TABLE deliveries (
    id                uuid PRIMARY KEY,
    tenant_id         uuid        NOT NULL REFERENCES tenants (id),
    event_id          uuid        NOT NULL REFERENCES events (id),
    endpoint_id       uuid        NOT NULL REFERENCES endpoints (id),
    status            text        NOT NULL CHECK (status IN
                          ('PENDING', 'IN_FLIGHT', 'SUCCEEDED', 'RETRY_SCHEDULED', 'DEAD')),
    attempt_count     int         NOT NULL DEFAULT 0,
    next_retry_at     timestamptz,
    last_status_code  int,
    last_error        text,
    -- When a worker took this delivery. A claim that is too old belongs to a worker that died.
    claimed_at        timestamptz,
    created_at        timestamptz NOT NULL,
    updated_at        timestamptz NOT NULL,
    -- Reading the same event from Kafka twice can't create a second delivery.
    UNIQUE (event_id, endpoint_id),
    CHECK ((status = 'IN_FLIGHT') = (claimed_at IS NOT NULL))
);

CREATE INDEX deliveries_tenant_idx ON deliveries (tenant_id, id);

CREATE TABLE delivery_attempts (
    id              uuid PRIMARY KEY,
    delivery_id     uuid        NOT NULL REFERENCES deliveries (id),
    attempt_number  int         NOT NULL,
    status_code     int,
    latency_ms      bigint,
    error           text,
    attempted_at    timestamptz NOT NULL,
    UNIQUE (delivery_id, attempt_number)
);
