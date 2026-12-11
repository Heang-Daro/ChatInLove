package org.dr.dto.response;

import lombok.Builder;

import java.time.Instant;

@Builder
public record UserBlockResponse(
        String id,
        String userId,
        String username,
        String displayName,
        String profileImageUrl,
        Instant blockedAt
) {}
