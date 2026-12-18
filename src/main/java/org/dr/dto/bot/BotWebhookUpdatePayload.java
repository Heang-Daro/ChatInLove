package org.dr.dto.bot;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;

import java.time.Instant;
import java.util.List;

/**
 * Outgoing webhook update payload dispatched by {@link org.dr.service.BotDispatchService}.
 */
@Builder
public record BotWebhookUpdatePayload(
        String updateId,
        WebhookMessage message
) {
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WebhookMessage(
            String messageId,
            String chatId,
            String conversationId,
            String conversationType,
            WebhookSender sender,
            String text,
            String messageType,
            String fileUrl,
            String fileName,
            String mimeType,
            Long fileSize,
            String replyToMessageId,
            String replyToSenderId,
            WebhookReplyToMessage replyToMessage,
            String callbackData,
            List<String> mentionedUserIds,
            Boolean isMentioned,
            Instant sentAt
    ) {}

    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WebhookReplyToMessage(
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

    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WebhookSender(
            String id,
            String name,
            String plan
    ) {}
}
