UPDATE bots
SET name = 'Resume Builder'
WHERE bot_user_id IN (
    SELECT id FROM users WHERE LOWER(username) = 'resume_builder_bot'
);

UPDATE users u
SET display_name = b.name
FROM bots b
WHERE b.bot_user_id = u.id
  AND (u.display_name IS NULL OR TRIM(u.display_name) = '')
  AND b.name IS NOT NULL
  AND TRIM(b.name) <> '';

UPDATE users
SET display_name = 'Resume Builder'
WHERE LOWER(username) = 'resume_builder_bot';
