package org.dr.dto.bot;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Built-in trigger/response auto-reply rule executed when a user messages a bot.
 */
public record BotAutoReplyRuleDto(
        @NotBlank(message = "Trigger is required")
        @Size(max = 128, message = "Trigger must be at most 128 characters")
        String trigger,

        @NotBlank(message = "Response is required")
        @Size(max = 4000, message = "Response must be at most 4000 characters")
        String response
) {}
