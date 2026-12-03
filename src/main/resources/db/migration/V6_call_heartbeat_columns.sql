-- =============================================================================
-- V6 - Per-participant heartbeat columns for ACTIVE private calls
-- =============================================================================
-- Used to detect "ghost" ACTIVE calls (app crash / network loss) so that a
-- sweeper can end them and free both users from being permanently "busy".

ALTER TABLE call_sessions
    ADD COLUMN IF NOT EXISTS caller_heartbeat_at TIMESTAMP(6);

ALTER TABLE call_sessions
    ADD COLUMN IF NOT EXISTS receiver_heartbeat_at TIMESTAMP(6);

-- Existing ACTIVE calls get a fresh baseline so they are not killed on deploy.
UPDATE call_sessions
   SET caller_heartbeat_at   = COALESCE(caller_heartbeat_at,   NOW()),
       receiver_heartbeat_at = COALESCE(receiver_heartbeat_at, NOW())
 WHERE status = 'ACTIVE';

CREATE INDEX IF NOT EXISTS idx_call_active_status
    ON call_sessions (status)
    WHERE status = 'ACTIVE';