package org.dr.dto.bot;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Request body for {@code POST /api/bot-api/sendMessage}.
 */
public record BotSendMessageRequest(
        @NotBlank(message = "chatId is required")
        String chatId,

        @NotBlank(message = "text is required")
        @Size(max = 8000, message = "text must be at most 8000 characters")
        String text,

        List<List<@Valid InlineKeyboardButtonDto>> buttons
) {}
