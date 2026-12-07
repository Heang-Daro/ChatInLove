-- =============================================================================
-- V18 - Secure Profile Sharing & Deep Linking
-- =============================================================================

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS share_token VARCHAR(128);

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS display_name VARCHAR(120);

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS bio VARCHAR(500);

CREATE UNIQUE INDEX IF NOT EXISTS idx_users_share_token_unique
    ON users (share_token)
    WHERE share_token IS NOT NULL;
