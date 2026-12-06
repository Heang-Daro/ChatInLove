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
        String profileImageUrl,
        MemberPermissionsResponse permissions
) {
    public ConversationMemberResponse(String userId, String username, ConversationMemberRole role,
            Instant joinedAt, Instant leftAt) {
        this(userId, username, role, joinedAt, leftAt, null, null);
    }

    public ConversationMemberResponse(String userId, String username, ConversationMemberRole role,
            Instant joinedAt, Instant leftAt, String profileImageUrl) {
        this(userId, username, role, joinedAt, leftAt, profileImageUrl, null);
    }
}
