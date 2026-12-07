package org.dr.dto.bot;

import lombok.Builder;

import java.time.Instant;
import java.util.List;

/**
 * Response body for {@code GET /api/bot-api/getMe}.
 */
@Builder
public record BotProfileResponse(
        String id,
        String botUserId,
        String name,
        String username,
        String description,
        boolean isBot,
        boolean isActive,
        List<BotCommandDto> commands,
        Instant createdAt
) {}
