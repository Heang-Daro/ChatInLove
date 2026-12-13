ALTER TABLE users ADD COLUMN plan_tier VARCHAR(16) NOT NULL DEFAULT 'FREE';
ALTER TABLE users ADD COLUMN plan_expires_at TIMESTAMP WITH TIME ZONE;

CREATE TABLE IF NOT EXISTS bot_usage_quotas (
    id VARCHAR(36) PRIMARY KEY,
    bot_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(36) NOT NULL,
    period_key VARCHAR(16) NOT NULL,
    used_count INT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_bot_usage_quotas_bot_user_period UNIQUE (bot_id, user_id, period_key)
);

CREATE INDEX IF NOT EXISTS idx_bot_usage_quotas_user_period
    ON bot_usage_quotas (user_id, period_key);
