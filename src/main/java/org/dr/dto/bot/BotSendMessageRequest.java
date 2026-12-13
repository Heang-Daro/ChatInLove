package org.dr.dto.bot;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.dr.model.enums.MessageType;

import java.util.List;

/**
 * Request body for {@code POST /api/bot-api/sendMessage}.
 * Supports plain text, inline buttons, and optional remote media/document URLs
 * ({@code IMAGE} or {@code FILE}) with {@code text} used as the caption.
 */
public record BotSendMessageRequest(
        @NotBlank(message = "chatId is required")
        String chatId,

        @Size(max = 8000, message = "text must be at most 8000 characters")
        String text,

        List<List<@Valid InlineKeyboardButtonDto>> buttons,

        @Size(max = 2048, message = "mediaUrl must be at most 2048 characters")
        String mediaUrl,

        MessageType messageType,

        @Size(max = 255, message = "fileName must be at most 255 characters")
        String fileName,

        @Size(max = 128, message = "mimeType must be at most 128 characters")
        String mimeType,

        Long fileSize
) {
    /** Backwards-compatible constructor for text + buttons only. */
    public BotSendMessageRequest(String chatId, String text, List<List<InlineKeyboardButtonDto>> buttons) {
        this(chatId, text, buttons, null, null, null, null, null);
    }
}
