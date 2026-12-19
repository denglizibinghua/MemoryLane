-- ============================================================
-- V16 — optional dedicated API key for embedding requests
--   * blank/NULL falls back to the chat provider key (ai_settings.api_key)
--   * lets chat and embeddings use different providers/accounts independently
-- ============================================================

ALTER TABLE ai_settings
    ADD COLUMN IF NOT EXISTS embedding_api_key VARCHAR(512);
