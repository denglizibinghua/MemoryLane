-- ============================================================
-- V13 — v1.0.0 retrieval + memory reliability foundations
--   * embedding provenance (model key + dimension per vector)
--   * independent embedding API base (OpenAI-compatible endpoints)
--   * memory version review / undo fields
--   * asynchronous extraction task state per conversation
-- ============================================================

-- Independent endpoint for embedding calls (chat provider may use a different host)
ALTER TABLE ai_settings
    ADD COLUMN IF NOT EXISTS embedding_api_base VARCHAR(512);

-- Record which embedding space produced each vector. Never mix models/dimensions.
ALTER TABLE memories
    ADD COLUMN IF NOT EXISTS embedding_model VARCHAR(160),
    ADD COLUMN IF NOT EXISTS embedding_dim INT;

-- Memory versioning: old row keeps valid_until + superseded_by; uncertain conflicts stay active for review.
ALTER TABLE memories
    ADD COLUMN IF NOT EXISTS superseded_by BIGINT REFERENCES memories(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS needs_review BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS review_reason VARCHAR(255);

CREATE INDEX IF NOT EXISTS idx_memories_contact_valid ON memories(contact_id, valid_until);

-- Extraction tasks: track failures per import, cap attempts, allow idempotent manual retries.
CREATE TABLE IF NOT EXISTS extraction_tasks (
    id              BIGSERIAL PRIMARY KEY,
    contact_id      BIGINT NOT NULL REFERENCES contacts(id) ON DELETE CASCADE,
    conversation_id BIGINT REFERENCES conversations(id) ON DELETE SET NULL,
    message_ids     BIGINT[] NOT NULL,
    status          VARCHAR(20) NOT NULL DEFAULT 'pending',
    attempts        INT NOT NULL DEFAULT 0,
    max_attempts    INT NOT NULL DEFAULT 3,
    memory_count    INT NOT NULL DEFAULT 0,
    last_error      TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at     TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_extraction_tasks_contact ON extraction_tasks(contact_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_extraction_tasks_status ON extraction_tasks(status, created_at);
