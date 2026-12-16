package org.dr.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import org.dr.model.enums.MessageType;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Builder
public record MessageResponse(
        String id,
        String conversationId,
        String senderId,
        String senderUsername,
        MessageType type,
        String content,
        boolean isRead,
        Instant createdAt,
        Instant editedAt,
        Instant deletedAt,
        String relatedCallId,
        /**
         * Monotonic server-side cursor. Clients send it back as
         * {@code ?after=<sequenceId>} to fetch only the messages they missed
         * instead of the newest page.
         */
        Long sequenceId,
        @JsonProperty("isEncrypted")
        boolean isEncrypted,
        String encryptionAlgorithm,
        Integer senderKeyVersion,
        String encryptionIv,
        Map<String, Object> metadata,
        List<MessageReactionResponse> reactions,
        ReplyToMessageSummary replyToMessage,
        List<String> mentionedUserIds
) {
    /** Backwards compatible constructor without sequence id, encryption, metadata, reactions, replyTo, or mentions. */
    public MessageResponse(String id, String conversationId, String senderId, String senderUsername,
                           MessageType type, String content, boolean isRead, Instant createdAt,
                           Instant editedAt, Instant deletedAt, String relatedCallId) {
        this(id, conversationId, senderId, senderUsername, type, content, isRead, createdAt,
                editedAt, deletedAt, relatedCallId, null, false, null, null, null, null, null, null, null);
    }

    /** Backwards compatible constructor without encryption, metadata, reactions, replyTo, or mentions. */
    public MessageResponse(String id, String conversationId, String senderId, String senderUsername,
                           MessageType type, String content, boolean isRead, Instant createdAt,
                           Instant editedAt, Instant deletedAt, String relatedCallId, Long sequenceId) {
        this(id, conversationId, senderId, senderUsername, type, content, isRead, createdAt,
                editedAt, deletedAt, relatedCallId, sequenceId, false, null, null, null, null, null, null, null);
    }

    /** Backwards compatible constructor without reactions, replyTo, or mentions. */
    public MessageResponse(String id, String conversationId, String senderId, String senderUsername,
                           MessageType type, String content, boolean isRead, Instant createdAt,
                           Instant editedAt, Instant deletedAt, String relatedCallId, Long sequenceId,
                           boolean isEncrypted, String encryptionAlgorithm, Integer senderKeyVersion,
                           String encryptionIv) {
        this(id, conversationId, senderId, senderUsername, type, content, isRead, createdAt,
                editedAt, deletedAt, relatedCallId, sequenceId, isEncrypted, encryptionAlgorithm,
                senderKeyVersion, encryptionIv, null, null, null, null);
    }
}
