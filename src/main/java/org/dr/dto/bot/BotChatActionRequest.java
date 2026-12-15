package org.dr.dto.bot;

import jakarta.validation.constraints.NotBlank;

/**
 * Request payload for {@code POST /api/bot-api/sendChatAction} to broadcast
 * bot typing or voice-recording indicators to a conversation.
 */
public record BotChatActionRequest(
        @NotBlank(message = "chatId is required")
        String chatId,
        String action,
        Boolean isTyping
) {}
