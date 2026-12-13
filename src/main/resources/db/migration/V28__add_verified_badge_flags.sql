ALTER TABLE bots ADD COLUMN is_verified BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE users ADD COLUMN is_verified BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE bots
SET is_verified = TRUE
WHERE is_official = TRUE
   OR is_system = TRUE
   OR bot_user_id IN (SELECT id FROM users WHERE LOWER(username) IN ('resume_builder_bot', 'resume_bot'));

UPDATE users
SET is_verified = TRUE
WHERE LOWER(username) IN ('in_love', 'system_bot', 'resume_builder_bot', 'resume_bot');
