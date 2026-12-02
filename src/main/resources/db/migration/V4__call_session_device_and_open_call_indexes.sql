-- =============================================================================
-- V4 - Call session device tracking and open-call indexes
-- =============================================================================

-- --- call_sessions: add fields used by unified multi-device call policy
ALTER TABLE call_sessions
    ADD COLUMN IF NOT EXISTS caller_device_id VARCHAR(255);

ALTER TABLE call_sessions
    ADD COLUMN IF NOT EXISTS receiver_device_id VARCHAR(255);

ALTER TABLE call_sessions
    ADD COLUMN IF NOT EXISTS answered_at TIMESTAMP(6);

ALTER TABLE call_sessions
    ADD COLUMN IF NOT EXISTS end_reason VARCHAR(255);

-- --- group_call_sessions: caller device binding
ALTER TABLE group_call_sessions
    ADD COLUMN IF NOT EXISTS caller_device_id VARCHAR(255);

-- --- per-participant device binding for group calls
CREATE TABLE IF NOT EXISTS group_call_participant_devices (
    session_id VARCHAR(255) NOT NULL,
    user_id    VARCHAR(255) NOT NULL,
    device_id  VARCHAR(255),
    CONSTRAINT pk_group_call_participant_devices PRIMARY KEY (session_id, user_id)
);

-- --- Open-call indexes for sweeps and per-user conflict checks
CREATE INDEX IF NOT EXISTS idx_call_status_created_at
    ON call_sessions (status, created_at);

CREATE INDEX IF NOT EXISTS idx_call_open_by_caller
    ON call_sessions (caller_id)
    WHERE status IN ('RINGING', 'ACTIVE');

CREATE INDEX IF NOT EXISTS idx_call_open_by_receiver
    ON call_sessions (receiver_id)
    WHERE status IN ('RINGING', 'ACTIVE');
