package org.dr.dto.response;

import lombok.Builder;
import org.dr.model.enums.ConversationStatus;
import org.dr.model.enums.ConversationType;

import java.time.Instant;
import java.util.List;

@Builder
public record ConversationResponse(
        String id,
        ConversationType type,
        String name,
        String description,
        Instant createdAt,
        Instant lastMessageAt,
        List<ConversationMemberResponse> members,
        MessageResponse lastMessage,
        ConversationStatus status,
        String requesterId,
        String backgroundTemplate,
        ConversationPermissionsResponse permissions
) {
    public ConversationResponse(String id, ConversationType type, String name, String description,
            Instant createdAt, Instant lastMessageAt,
            List<ConversationMemberResponse> members, MessageResponse lastMessage) {
        this(id, type, name, description, createdAt, lastMessageAt, members, lastMessage,
                ConversationStatus.ACCEPTED, null, null, null);
    }
}
