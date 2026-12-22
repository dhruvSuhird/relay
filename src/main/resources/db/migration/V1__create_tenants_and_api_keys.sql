CREATE TABLE tenants (
    id          uuid PRIMARY KEY,
    name        text        NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    status      text        NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    created_at  timestamptz NOT NULL
);

CREATE TABLE api_keys (
    id            uuid PRIMARY KEY,
    tenant_id     uuid        NOT NULL REFERENCES tenants (id),
    name          text        NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    -- Public part of the key, used to find the row. The key itself is never stored.
    prefix        text        NOT NULL UNIQUE,
    key_hash      text        NOT NULL CHECK (length(key_hash) = 64),
    role          text        NOT NULL CHECK (role IN ('TENANT_OWNER', 'TENANT_VIEWER')),
    created_at    timestamptz NOT NULL,
    last_used_at  timestamptz,
    revoked_at    timestamptz
);

-- Serves "this tenant's keys, newest first": version 7 UUIDs sort by creation time.
CREATE INDEX api_keys_tenant_idx ON api_keys (tenant_id, id);
