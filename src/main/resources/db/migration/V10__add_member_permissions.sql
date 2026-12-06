-- Add per-member permission flags to conversation_members
ALTER TABLE conversation_members
    ADD COLUMN IF NOT EXISTS can_send_messages BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS can_send_media BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS can_add_members BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS can_remove_members BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS can_edit_group_info BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS can_start_calls BOOLEAN NOT NULL DEFAULT TRUE;

-- Existing OWNER and ADMIN members receive management permissions by default
UPDATE conversation_members
SET can_add_members = TRUE,
    can_remove_members = TRUE,
    can_edit_group_info = TRUE
WHERE role IN ('OWNER', 'ADMIN');
