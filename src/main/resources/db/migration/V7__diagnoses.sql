-- Finds an endpoint's last attempts without going through all of its deliveries. Empty on attempts
-- from before this version. Not a foreign key, because the delivery already has one.
ALTER TABLE delivery_attempts ADD COLUMN endpoint_id uuid;

-- Without a response time, nothing was sent or nobody knows the result.
CREATE INDEX delivery_attempts_endpoint_idx ON delivery_attempts (endpoint_id, attempted_at DESC)
    WHERE latency_ms IS NOT NULL;
