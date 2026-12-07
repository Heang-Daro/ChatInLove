package org.dr.dto.response;

import lombok.Builder;
import org.dr.model.enums.ConversationMemberRole;

import java.time.Instant;

@Builder
public record ConversationMemberResponse(
        String userId,
        String username,
        ConversationMemberRole role,
        Instant joinedAt,
        Instant leftAt,
        String profileImageUrl,
        MemberPermissionsResponse permissions,
        boolean isBot
) {
    public ConversationMemberResponse(String userId, String username, ConversationMemberRole role,
            Instant joinedAt, Instant leftAt) {
        this(userId, username, role, joinedAt, leftAt, null, null, false);
    }

    public ConversationMemberResponse(String userId, String username, ConversationMemberRole role,
            Instant joinedAt, Instant leftAt, String profileImageUrl) {
        this(userId, username, role, joinedAt, leftAt, profileImageUrl, null, false);
    }

    public ConversationMemberResponse(String userId, String username, ConversationMemberRole role,
            Instant joinedAt, Instant leftAt, String profileImageUrl, MemberPermissionsResponse permissions) {
        this(userId, username, role, joinedAt, leftAt, profileImageUrl, permissions, false);
    }
}
