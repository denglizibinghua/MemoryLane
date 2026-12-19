-- ============================================================
-- V14 — advisor on-demand rerank switch (only for fact questions)
-- ============================================================

ALTER TABLE ai_settings
    ADD COLUMN IF NOT EXISTS fact_rerank_enabled BOOLEAN NOT NULL DEFAULT FALSE;
