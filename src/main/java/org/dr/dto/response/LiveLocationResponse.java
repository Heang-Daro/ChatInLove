package org.dr.dto.response;

import lombok.Builder;
import org.dr.model.enums.LiveLocationStatus;

import java.time.Instant;

@Builder
public record LiveLocationResponse(
        String sessionId,
        String messageId,
        String conversationId,
        String userId,
        String username,
        String profileImageUrl,
        Double latitude,
        Double longitude,
        Double heading,
        Double speed,
        String label,
        LiveLocationStatus status,
        Instant startedAt,
        Instant expiresAt,
        Instant lastUpdatedAt,
        Instant endedAt
) {
}
