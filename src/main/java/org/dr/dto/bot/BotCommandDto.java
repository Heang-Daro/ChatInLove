package org.dr.dto.bot;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Slash command advertised by a bot (e.g. {@code /start}, {@code /help}).
 */
public record BotCommandDto(
        @NotBlank(message = "Command is required")
        @Size(max = 64, message = "Command must be at most 64 characters")
        String command,

        @NotBlank(message = "Description is required")
        @Size(max = 256, message = "Description must be at most 256 characters")
        String description
) {}
