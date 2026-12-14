UPDATE bots
SET is_official = FALSE
WHERE is_official = TRUE
  AND bot_user_id NOT IN (SELECT id FROM users WHERE LOWER(username) = 'in_love');
