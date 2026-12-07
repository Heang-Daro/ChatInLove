package org.dr.dto.response;

import lombok.Builder;

import org.dr.model.enums.MessageType;

import java.time.Instant;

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
        boolean isEncrypted,
        String encryptionAlgorithm,
        Integer senderKeyVersion,
        String encryptionIv
) {
    /** Backwards compatible constructor without sequence id or encryption fields. */
    public MessageResponse(String id, String conversationId, String senderId, String senderUsername,
                           MessageType type, String content, boolean isRead, Instant createdAt,
                           Instant editedAt, Instant deletedAt, String relatedCallId) {
        this(id, conversationId, senderId, senderUsername, type, content, isRead, createdAt,
                editedAt, deletedAt, relatedCallId, null, false, null, null, null);
    }

    /** Backwards compatible constructor without encryption fields. */
    public MessageResponse(String id, String conversationId, String senderId, String senderUsername,
                           MessageType type, String content, boolean isRead, Instant createdAt,
                           Instant editedAt, Instant deletedAt, String relatedCallId, Long sequenceId) {
        this(id, conversationId, senderId, senderUsername, type, content, isRead, createdAt,
                editedAt, deletedAt, relatedCallId, sequenceId, false, null, null, null);
    }
}
