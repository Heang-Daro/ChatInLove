-- Add OAuth2 provider metadata on users for Google / social login
ALTER TABLE users
    ADD COLUMN IF NOT EXISTS auth_provider VARCHAR(32) NOT NULL DEFAULT 'LOCAL',
    ADD COLUMN IF NOT EXISTS provider_id VARCHAR(255);

CREATE INDEX IF NOT EXISTS idx_users_provider
    ON users (auth_provider, provider_id);
