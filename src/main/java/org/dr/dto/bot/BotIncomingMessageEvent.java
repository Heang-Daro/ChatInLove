package org.dr.dto.bot;

import lombok.Builder;
import org.dr.model.enums.ConversationType;

import java.time.Instant;
import java.util.List;

/**
 * Internal domain event emitted after a non-bot user sends a message to a conversation
 * containing a bot member. Handled asynchronously after transaction commit by
 * {@link org.dr.service.BotDispatchService}.
 */
@Builder
public record BotIncomingMessageEvent(
        String messageId,
        String conversationId,
        ConversationType conversationType,
        String botUserId,
        String senderId,
        String senderName,
        String senderPlan,
        String text,
        String messageType,
        String fileUrl,
        String fileName,
        String mimeType,
        Long fileSize,
        String replyToMessageId,
        String replyToSenderId,
        ReplyToMessageContext replyToMessage,
        String callbackData,
        List<String> mentionedUserIds,
        Boolean isMentioned,
        Instant sentAt
) {
    /** Backwards-compatible constructor without media/plan/reply/mention fields. */
    public BotIncomingMessageEvent(
            String messageId,
            String conversationId,
            ConversationType conversationType,
            String botUserId,
            String senderId,
            String senderName,
            String text,
            String callbackData,
            Instant sentAt) {
        this(messageId, conversationId, conversationType, botUserId, senderId, senderName,
                null, text, "TEXT", null, null, null, null, null, null, null, callbackData, null, null, sentAt);
    }

    @Builder
    public record ReplyToMessageContext(
            String messageId,
            String senderId,
            String senderName,
            String text,
            String messageType,
            String fileUrl,
            String fileName,
            String mimeType,
            Long fileSize
    ) {}
}
