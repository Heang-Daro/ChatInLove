package org.dr.dto.bot;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Interactive inline keyboard button attached to a bot message.
 */
public record InlineKeyboardButtonDto(
        @NotBlank(message = "Button text is required")
        @Size(max = 128, message = "Button text must be at most 128 characters")
        String text,

        @NotBlank(message = "Button callbackData is required")
        @Size(max = 256, message = "Button callbackData must be at most 256 characters")
        String callbackData
) {}
