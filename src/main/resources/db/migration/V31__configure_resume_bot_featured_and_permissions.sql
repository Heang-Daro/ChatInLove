ALTER TABLE bots ADD COLUMN is_featured BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE bots
SET is_verified = TRUE,
    is_featured = TRUE,
    allow_calls = FALSE,
    allow_voice = FALSE,
    allow_group_invite = FALSE,
    allow_files = TRUE,
    allow_user_messages = TRUE
WHERE bot_user_id IN (
    SELECT id FROM users WHERE LOWER(username) IN ('resume_builder_bot', 'resume_bot')
);
