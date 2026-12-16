package org.dr.dto.bot;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request payload for {@code POST /api/bot-api/handoff} allowing an official app bot
 * to warmly hand off a user to another official app bot (e.g. {@code @resume_builder_bot}).
 */
public record BotHandoffRequest(
        @NotBlank(message = "targetBotUsername is required")
        @Size(max = 64, message = "targetBotUsername must be at most 64 characters")
        String targetBotUsername,

        @NotBlank(message = "targetUserId is required")
        @Size(max = 64, message = "targetUserId must be at most 64 characters")
        String targetUserId,

        @Size(max = 64, message = "sourceConversationId must be at most 64 characters")
        String sourceConversationId,

        @Size(max = 4000, message = "userMessage must be at most 4000 characters")
        String userMessage,

        @Size(max = 2000, message = "greetingText must be at most 2000 characters")
        String greetingText
) {}
