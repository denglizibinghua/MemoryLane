-- ============================================================
-- V17 — track manual edits to memories
--   * manual creations have no source_msg_ids
--   * edits record edited_at so the UI can distinguish corrected rows
-- ============================================================

ALTER TABLE memories
    ADD COLUMN IF NOT EXISTS edited_at TIMESTAMPTZ;
