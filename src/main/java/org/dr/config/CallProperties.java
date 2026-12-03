package org.dr.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "chat.call")
@Data
public class CallProperties {
    private int takeoverRequestTimeoutSeconds = 15;
    private int ringingTimeoutSeconds = 45;

    /** How long a participant's WebSocket may stay offline before an ACTIVE call is ended. */
    private int disconnectGraceSeconds = 15;

    /** Max silence from a participant's CALL_HEARTBEAT before the call is ended (only if enforced). */
    private int heartbeatTimeoutSeconds = 30;
    private int heartbeatSweepIntervalSeconds = 10;
    private int ringingSweepIntervalSeconds = 10;
    private int activeCallSafetyIntervalSeconds = 30;
    private int maxActiveCallsPerUser = 1;

    /**
     * When true, ACTIVE calls whose participant stopped sending CALL_HEARTBEAT are ended.
     * Keep false until every client version sends CALL_HEARTBEAT every ~10s,
     * otherwise calls of old clients would be ended after heartbeatTimeoutSeconds.
     */
    private boolean heartbeatEnforced = false;
}