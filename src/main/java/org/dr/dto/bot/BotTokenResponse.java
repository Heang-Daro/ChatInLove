package org.dr.dto.bot;

import lombok.Builder;

import java.time.Instant;

@Builder
public record BotTokenResponse(
        String botId,
        String botToken,
        Instant updatedAt
) {}
