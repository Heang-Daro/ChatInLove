-- SOC (Security Operations Center) threat events and persisted IP blocklist
CREATE TABLE IF NOT EXISTS security_events (
    id VARCHAR(255) PRIMARY KEY,
    event_type VARCHAR(64) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    ip_address VARCHAR(64),
    user_id VARCHAR(255),
    email VARCHAR(255),
    path VARCHAR(255),
    user_agent VARCHAR(512),
    details TEXT,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sec_events_created_at
    ON security_events (created_at DESC);

CREATE INDEX IF NOT EXISTS idx_sec_events_ip_created
    ON security_events (ip_address, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_sec_events_severity_created
    ON security_events (severity, created_at DESC);

CREATE TABLE IF NOT EXISTS blocked_ips (
    id VARCHAR(255) PRIMARY KEY,
    ip_address VARCHAR(64) NOT NULL UNIQUE,
    reason VARCHAR(512) NOT NULL,
    blocked_by VARCHAR(128) NOT NULL,
    blocked_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ,
    active BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE INDEX IF NOT EXISTS idx_blocked_ips_active
    ON blocked_ips (active, expires_at);
