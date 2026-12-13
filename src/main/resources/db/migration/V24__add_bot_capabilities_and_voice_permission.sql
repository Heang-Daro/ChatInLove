ALTER TABLE bots ADD COLUMN allow_calls BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE bots ADD COLUMN allow_voice BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE bots ADD COLUMN allow_files BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE bots ADD COLUMN allow_group_invite BOOLEAN NOT NULL DEFAULT TRUE;

UPDATE bots
SET allow_calls = FALSE,
    allow_voice = FALSE,
    allow_files = FALSE,
    allow_group_invite = FALSE
WHERE is_system = TRUE;

ALTER TABLE conversation_members ADD COLUMN can_send_voice BOOLEAN NOT NULL DEFAULT TRUE;
