-- ============================================================
-- V15 — separate event time from record time (created_at / valid_from)
-- ============================================================

ALTER TABLE memories
    ADD COLUMN IF NOT EXISTS event_time TIMESTAMPTZ;
