-- Finds deliveries whose worker died. Only those being sent right now are in here.
CREATE INDEX deliveries_claimed_idx ON deliveries (claimed_at) WHERE status = 'IN_FLIGHT';

ALTER TABLE endpoints
    -- After a rotation, deliveries are signed with both secrets until this one expires.
    ADD COLUMN previous_secret_enc        bytea,
    ADD COLUMN previous_secret_expires_at timestamptz,
    ADD CHECK ((previous_secret_enc IS NULL) = (previous_secret_expires_at IS NULL));
