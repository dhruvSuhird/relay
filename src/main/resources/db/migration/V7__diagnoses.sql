-- Finds an endpoint's last attempts without going through all of its deliveries. Empty on attempts
-- from before this version. Not a foreign key, because the delivery already has one.
ALTER TABLE delivery_attempts ADD COLUMN endpoint_id uuid;

-- Without a response time, nothing was sent or nobody knows the result.
CREATE INDEX delivery_attempts_endpoint_idx ON delivery_attempts (endpoint_id, attempted_at DESC)
    WHERE latency_ms IS NOT NULL;

-- One request for an explanation of why an endpoint keeps failing.
CREATE TABLE diagnoses (
    id            uuid PRIMARY KEY,
    tenant_id     uuid        NOT NULL REFERENCES tenants (id),
    endpoint_id   uuid        NOT NULL REFERENCES endpoints (id),
    status        text        NOT NULL CHECK (status IN ('WAITING', 'DONE', 'FAILED', 'REFUSED')),
    -- Exactly what the AI gets to see.
    evidence      jsonb       NOT NULL,
    tries         int         NOT NULL DEFAULT 0,
    -- Set before each try, so that another instance takes over if this one dies.
    next_try_at   timestamptz,
    summary       text,
    likely_cause  text,
    next_steps    text[],
    model         text,
    created_at    timestamptz NOT NULL,
    CHECK ((status = 'WAITING') = (next_try_at IS NOT NULL)),
    CHECK ((status = 'DONE') = (summary IS NOT NULL AND likely_cause IS NOT NULL
        AND next_steps IS NOT NULL AND model IS NOT NULL))
);

CREATE INDEX diagnoses_endpoint_idx ON diagnoses (endpoint_id, created_at DESC);
-- For the daily limits.
CREATE INDEX diagnoses_created_idx ON diagnoses (created_at);
CREATE INDEX diagnoses_waiting_idx ON diagnoses (next_try_at) WHERE status = 'WAITING';
