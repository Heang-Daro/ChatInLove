-- =============================================================================
-- V17 - Native Bot Platform (Telegram-style Bots, Webhooks, Auto-Replies, Buttons)
-- =============================================================================

-- 1. Extend users table for bot accounts
ALTER TABLE users
    ADD COLUMN IF NOT EXISTS is_bot BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS owner_id VARCHAR(255);

CREATE INDEX IF NOT EXISTS idx_users_is_bot ON users (is_bot);
CREATE INDEX IF NOT EXISTS idx_users_owner_id ON users (owner_id);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'fk_users_owner'
    ) THEN
        ALTER TABLE users
            ADD CONSTRAINT fk_users_owner
            FOREIGN KEY (owner_id) REFERENCES users (id) ON DELETE SET NULL;
    END IF;
END $$;

-- 2. Create bots table
CREATE TABLE IF NOT EXISTS bots (
    id               VARCHAR(255) PRIMARY KEY,
    bot_user_id      VARCHAR(255) NOT NULL UNIQUE,
    name             VARCHAR(120) NOT NULL,
    description      TEXT,
    bot_token        VARCHAR(255) NOT NULL UNIQUE,
    webhook_url      TEXT,
    webhook_secret   VARCHAR(255),
    commands         JSONB        NOT NULL DEFAULT '[]'::jsonb,
    auto_reply_rules JSONB        NOT NULL DEFAULT '[]'::jsonb,
    is_active        BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_bots_bot_user
        FOREIGN KEY (bot_user_id) REFERENCES users (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_bots_is_active ON bots (is_active);

-- 3. Extend messages table with JSONB metadata for interactive buttons & callbacks
ALTER TABLE messages
    ADD COLUMN IF NOT EXISTS metadata JSONB;
