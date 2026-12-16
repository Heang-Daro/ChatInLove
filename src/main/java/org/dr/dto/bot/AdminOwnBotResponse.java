package org.dr.dto.bot;

import lombok.Builder;

import java.time.Instant;

/**
 * Dashboard DTO representing a bot strictly owned by the currently logged-in Admin.
 */
@Builder
public record AdminOwnBotResponse(
        String id,
        String botUserId,
        String name,
        String username,
        String profileImageUrl,
        String webhookUrl,
        boolean isActive,
        boolean isOfficial,
        boolean isVerified,
        boolean isFeatured,
        boolean receiveAllGroupMessages,
        boolean allowVoice,
        boolean allowFiles,
        boolean allowCalls,
        boolean allowGroupInvite,
        Instant createdAt
) {}
