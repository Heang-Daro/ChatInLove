UPDATE bots
SET receive_all_group_messages = TRUE,
    is_verified = TRUE,
    is_featured = TRUE,
    allow_group_invite = TRUE,
    allow_calls = FALSE,
    allow_voice = FALSE,
    allow_files = TRUE,
    allow_user_messages = TRUE
WHERE bot_user_id IN (
    SELECT id FROM users WHERE LOWER(username) IN ('in_love_assistance_bot', 'inlove_ai')
);

UPDATE users
SET is_verified = TRUE
WHERE LOWER(username) IN ('in_love_assistance_bot', 'inlove_ai');
