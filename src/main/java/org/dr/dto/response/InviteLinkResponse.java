package org.dr.dto.response;

import lombok.Builder;

import java.time.Instant;

@Builder
public record InviteLinkResponse(
        String id,
        String conversationId,
        String token,
        String inviteUrl,
        Instant expiresAt,
        Integer maxUses,
        Integer usesCount,
        boolean revoked,
        Instant createdAt
) {
}
