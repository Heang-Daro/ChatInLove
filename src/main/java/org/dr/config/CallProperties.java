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
    private int disconnectGraceSeconds = 15;
    private int heartbeatTimeoutSeconds = 30;
    private int heartbeatSweepIntervalSeconds = 10;
    private int ringingSweepIntervalSeconds = 10;
    private int activeCallSafetyIntervalSeconds = 30;
    private int maxActiveCallsPerUser = 1;
}
