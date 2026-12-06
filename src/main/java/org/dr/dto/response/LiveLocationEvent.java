package org.dr.dto.response;

import lombok.Builder;
import org.dr.model.enums.LiveLocationStatus;

import java.time.Instant;

@Builder
public record LiveLocationEvent(
        String eventType,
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
        Instant expiresAt,
        Instant lastUpdatedAt
) {
}
