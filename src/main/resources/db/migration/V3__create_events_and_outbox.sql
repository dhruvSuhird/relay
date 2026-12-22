CREATE TABLE events (
    id               uuid PRIMARY KEY,
    tenant_id        uuid        NOT NULL REFERENCES tenants (id),
    type             text        NOT NULL CHECK (length(type) BETWEEN 1 AND 100),
    payload          jsonb       NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    idempotency_key  text        NOT NULL CHECK (length(idempotency_key) BETWEEN 1 AND 255),
    created_at       timestamptz NOT NULL,
    -- This is what makes a repeated request safe, even when both arrive at the same moment.
    UNIQUE (tenant_id, idempotency_key)
);

-- One row per event that Kafka must hear about, written in the same transaction as the event.
CREATE TABLE outbox (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id      uuid        NOT NULL UNIQUE REFERENCES events (id),
    created_at    timestamptz NOT NULL,
    published_at  timestamptz
);

-- Stays small however large the table grows, because published rows leave it.
CREATE INDEX outbox_unpublished_idx ON outbox (id) WHERE published_at IS NULL;
