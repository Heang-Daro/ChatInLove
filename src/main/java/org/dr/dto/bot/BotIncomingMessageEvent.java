package org.dr.dto.bot;

import lombok.Builder;
import org.dr.model.enums.ConversationType;

import java.time.Instant;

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
        String text,
        String callbackData,
        Instant sentAt
) {}
