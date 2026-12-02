-- =============================================================================
-- V5 - Unified call concurrency policy indexes and column updates
-- =============================================================================

-- Partial index for open private calls by caller
CREATE INDEX IF NOT EXISTS idx_call_open_by_caller_v5
    ON call_sessions (caller_id)
    WHERE status IN ('RINGING', 'ACTIVE');

-- Partial index for open private calls by receiver
CREATE INDEX IF NOT EXISTS idx_call_open_by_receiver_v5
    ON call_sessions (receiver_id)
    WHERE status IN ('RINGING', 'ACTIVE');

-- Partial index for open group calls by conversation
CREATE INDEX IF NOT EXISTS idx_group_call_open_by_conv
    ON group_call_sessions (conversation_id)
    WHERE status IN ('RINGING', 'ACTIVE');
