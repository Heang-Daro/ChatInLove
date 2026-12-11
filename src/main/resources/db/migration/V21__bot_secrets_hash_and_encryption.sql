ALTER TABLE bots ADD COLUMN IF NOT EXISTS bot_token_hash VARCHAR(64);
UPDATE bots SET bot_token_hash = ENCODE(DIGEST(bot_token, 'sha256'), 'hex') WHERE bot_token_hash IS NULL AND bot_token IS NOT NULL;
ALTER TABLE bots ALTER COLUMN bot_token_hash SET NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_bots_bot_token_hash ON bots (bot_token_hash);
ALTER TABLE bots DROP COLUMN IF EXISTS bot_token;
