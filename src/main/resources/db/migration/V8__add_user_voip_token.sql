-- Add optional voip_token column to users for iOS PushKit / CallKit token storage
ALTER TABLE users
    ADD COLUMN IF NOT EXISTS voip_token VARCHAR(1024);
