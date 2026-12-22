CREATE TABLE endpoints (
    id           uuid PRIMARY KEY,
    tenant_id    uuid        NOT NULL REFERENCES tenants (id),
    url          text        NOT NULL CHECK (length(url) <= 2048),
    -- AES-GCM output, tied to this row's id. See SecretCipher for the layout.
    secret_enc   bytea       NOT NULL,
    event_types  text[]      NOT NULL CHECK (cardinality(event_types) > 0),
    status       text        NOT NULL CHECK (status IN ('ACTIVE', 'PAUSED', 'FAILING')),
    created_at   timestamptz NOT NULL,
    updated_at   timestamptz NOT NULL,
    -- Soft delete: delivery history will keep referring to the endpoint.
    deleted_at   timestamptz
);

CREATE INDEX endpoints_tenant_idx ON endpoints (tenant_id, id) WHERE deleted_at IS NULL;
