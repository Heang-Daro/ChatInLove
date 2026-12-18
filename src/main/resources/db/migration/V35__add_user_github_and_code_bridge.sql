CREATE TABLE IF NOT EXISTS user_github_connections (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL UNIQUE,
    github_user_id BIGINT,
    github_username VARCHAR(120) NOT NULL,
    avatar_url TEXT,
    access_token_encrypted TEXT NOT NULL,
    scopes VARCHAR(255),
    connected_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS user_code_bridges (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36),
    device_name VARCHAR(120) NOT NULL,
    workspace_name VARCHAR(255) NOT NULL,
    pairing_code VARCHAR(16) NOT NULL,
    bridge_token_hash VARCHAR(64) NOT NULL UNIQUE,
    status VARCHAR(24) NOT NULL,
    pairing_expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    last_seen_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_user_code_bridges_user_status
    ON user_code_bridges (user_id, status);

CREATE INDEX IF NOT EXISTS idx_user_code_bridges_pairing
    ON user_code_bridges (pairing_code, status);
