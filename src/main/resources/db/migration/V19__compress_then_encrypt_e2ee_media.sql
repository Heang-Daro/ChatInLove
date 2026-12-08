-- =============================================================================
-- V19 - Compress-then-Encrypt E2EE Image & Video Pipeline Metadata
-- =============================================================================
-- Stores ONLY non-sensitive ciphertext/transport metadata on the server.
-- NEVER creates columns for aes_key, iv, plaintext_sha256,
-- original_filename (when encrypted), media dimensions, or EXIF metadata.
-- =============================================================================

-- 1. Guarantee messages.content is TEXT (supports ~1.5 KB to 64 KB E2EE JSON envelopes)
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = current_schema()
          AND table_name = 'messages'
          AND column_name = 'content'
          AND data_type <> 'text'
    ) THEN
        ALTER TABLE messages ALTER COLUMN content TYPE TEXT;
    END IF;
END $$;

-- 2. Extend media_upload_sessions with non-sensitive E2EE metadata
ALTER TABLE media_upload_sessions
    ADD COLUMN IF NOT EXISTS is_encrypted BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS encrypted_size_bytes BIGINT,
    ADD COLUMN IF NOT EXISTS encrypted_sha256 VARCHAR(64),
    ADD COLUMN IF NOT EXISTS content_type VARCHAR(128) NOT NULL DEFAULT 'application/octet-stream',
    ADD COLUMN IF NOT EXISTS media_object_id VARCHAR(64),
    ADD COLUMN IF NOT EXISTS conversation_id VARCHAR(255);

-- Preserve MIME content_type on existing legacy unencrypted upload sessions
UPDATE media_upload_sessions
SET content_type = COALESCE(NULLIF(mime_type, ''), 'application/octet-stream')
WHERE is_encrypted = FALSE
  AND content_type = 'application/octet-stream'
  AND mime_type IS NOT NULL;

-- 3. Create media_objects metadata table for protected media downloads (/api/media/files/{id})
CREATE TABLE IF NOT EXISTS media_objects (
    id                   VARCHAR(64)  PRIMARY KEY,
    uploader_id          VARCHAR(64)  NOT NULL,
    conversation_id      VARCHAR(255),
    upload_session_id    VARCHAR(64),
    storage_backend      VARCHAR(24)  NOT NULL DEFAULT 'LOCAL',
    storage_key          TEXT         NOT NULL,
    is_encrypted         BOOLEAN      NOT NULL DEFAULT FALSE,
    encrypted_size_bytes BIGINT,
    encrypted_sha256     VARCHAR(64),
    content_type         VARCHAR(128) NOT NULL DEFAULT 'application/octet-stream',
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_media_objects_uploader ON media_objects (uploader_id);
CREATE INDEX IF NOT EXISTS idx_media_objects_conversation ON media_objects (conversation_id);
CREATE INDEX IF NOT EXISTS idx_media_objects_upload_session ON media_objects (upload_session_id);
