package org.dr.dto.response;

import lombok.Builder;
import org.dr.model.enums.InviteStatus;

import java.time.Instant;

@Builder
public record GroupInviteResponse(
        String id,
        String conversationId,
        String conversationName,
        String invitedByUsername,
        InviteStatus status,
        Instant createdAt,
        Instant respondedAt
) {
}
