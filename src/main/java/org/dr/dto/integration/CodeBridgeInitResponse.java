package org.dr.dto.integration;

import lombok.Builder;

import java.time.Instant;

@Builder
public record CodeBridgeInitResponse(
        String bridgeId,
        String pairingCode,
        String bridgeToken,
        Instant expiresAt
) {}
