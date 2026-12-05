package org.dr.dto.response;

import lombok.Builder;
import org.dr.model.enums.ConversationMemberRole;
import org.dr.model.enums.ConversationStatus;

import java.time.Instant;

@Builder
public record ConversationMemberResponse(
        String userId,
        String username,
        ConversationMemberRole role,
        Instant joinedAt,
        Instant leftAt,
        String profileImageUrl
) {
    public ConversationMemberResponse(String userId, String username, ConversationMemberRole role,
            Instant joinedAt, Instant leftAt) {
        this(userId, username, role, joinedAt, leftAt, null);
    }
}
