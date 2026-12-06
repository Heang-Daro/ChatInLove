-- Add optional background_template column to conversations for chat background templates
ALTER TABLE conversations
    ADD COLUMN IF NOT EXISTS background_template VARCHAR(255);
