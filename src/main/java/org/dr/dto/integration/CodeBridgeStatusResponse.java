package org.dr.dto.integration;

import lombok.Builder;

import java.time.Instant;

@Builder
public record CodeBridgeStatusResponse(
        String bridgeId,
        String deviceName,
        String workspaceName,
        String status,
        Instant lastSeenAt,
        Instant createdAt
) {}
