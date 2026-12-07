-- Store per-device FCM and VoIP push tokens for multi-device push delivery
ALTER TABLE device_sessions
    ADD COLUMN IF NOT EXISTS fcm_token VARCHAR(1024),
    ADD COLUMN IF NOT EXISTS voip_token VARCHAR(1024);
