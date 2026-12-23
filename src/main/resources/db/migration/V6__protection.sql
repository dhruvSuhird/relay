-- Finds deliveries whose worker died. Only those being sent right now are in here.
CREATE INDEX deliveries_claimed_idx ON deliveries (claimed_at) WHERE status = 'IN_FLIGHT';
