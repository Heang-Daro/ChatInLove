-- Store conversation_id on call_sessions so CALLEE_RINGING and recovery signals include it
ALTER TABLE call_sessions
    ADD COLUMN IF NOT EXISTS conversation_id VARCHAR(255);
