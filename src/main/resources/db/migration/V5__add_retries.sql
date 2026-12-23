ALTER TABLE deliveries
    -- Attempts used before the last replay. A replay starts a new round, but numbers keep counting.
    ADD COLUMN replayed_after      int NOT NULL DEFAULT 0,
    -- Empty on a dead delivery means the dead-letter topic doesn't have it yet.
    ADD COLUMN dead_letter_sent_at timestamptz,
    -- Without a time, the retry scheduler would never find it.
    ADD CHECK ((status = 'RETRY_SCHEDULED') = (next_retry_at IS NOT NULL));

-- Only the rows that the scheduler looks for every second, so these stay small.
CREATE INDEX deliveries_retry_idx ON deliveries (next_retry_at)
    WHERE status = 'RETRY_SCHEDULED';
CREATE INDEX deliveries_dead_letter_idx ON deliveries (updated_at)
    WHERE status = 'DEAD' AND dead_letter_sent_at IS NULL;
