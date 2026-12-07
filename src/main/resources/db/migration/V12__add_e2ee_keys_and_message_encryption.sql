-- End-to-End Encryption (E2EE) key bundles and message encryption metadata
CREATE TABLE IF NOT EXISTS user_e2ee_keys (
    id VARCHAR(255) PRIMARY KEY,
    user_id VARCHAR(255) NOT NULL UNIQUE,
    identity_public_key TEXT NOT NULL,
    signed_pre_key TEXT,
    signed_pre_key_signature TEXT,
    algorithm VARCHAR(64) NOT NULL DEFAULT 'X25519-AES-GCM',
    key_version INTEGER NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE IF NOT EXISTS e2ee_one_time_pre_keys (
    id VARCHAR(255) PRIMARY KEY,
    user_id VARCHAR(255) NOT NULL,
    key_id INTEGER NOT NULL,
    public_key TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_e2ee_otpk_user_created
    ON e2ee_one_time_pre_keys (user_id, created_at);

ALTER TABLE messages
    ADD COLUMN IF NOT EXISTS is_encrypted BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS encryption_algorithm VARCHAR(64),
    ADD COLUMN IF NOT EXISTS sender_key_version INTEGER,
    ADD COLUMN IF NOT EXISTS encryption_iv VARCHAR(255);
