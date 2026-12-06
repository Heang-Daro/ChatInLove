-- Live Location Sharing sessions
CREATE TABLE IF NOT EXISTS live_location_sessions (
    id VARCHAR(255) PRIMARY KEY,
    conversation_id VARCHAR(255) NOT NULL,
    message_id VARCHAR(255),
    user_id VARCHAR(255) NOT NULL,
    latitude DOUBLE PRECISION NOT NULL,
    longitude DOUBLE PRECISION NOT NULL,
    heading DOUBLE PRECISION,
    speed DOUBLE PRECISION,
    label VARCHAR(500),
    status VARCHAR(20) NOT NULL,
    started_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    last_updated_at TIMESTAMPTZ NOT NULL,
    ended_at TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_live_loc_conv_status
    ON live_location_sessions (conversation_id, status);

CREATE INDEX IF NOT EXISTS idx_live_loc_status_expires
    ON live_location_sessions (status, expires_at);
