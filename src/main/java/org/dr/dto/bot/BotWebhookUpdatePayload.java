package org.dr.dto.bot;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;

import java.time.Instant;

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
            WebhookSender sender,
            String text,
            String callbackData,
            Instant sentAt
    ) {}

    @Builder
    public record WebhookSender(
            String id,
            String name
    ) {}
}
