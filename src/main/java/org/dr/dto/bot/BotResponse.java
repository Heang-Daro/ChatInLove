package org.dr.dto.bot;

import lombok.Builder;

import java.time.Instant;
import java.util.List;

@Builder
public record BotResponse(
        String id,
        String botUserId,
        String name,
        String username,
        String profileImageUrl,
        String description,
        String ownerId,
        String botToken,
        String webhookUrl,
        boolean hasWebhookSecret,
        List<BotCommandDto> commands,
        List<BotAutoReplyRuleDto> autoReplyRules,
        boolean isActive,
        boolean isVerified,
        boolean isFeatured,
        boolean allowCalls,
        boolean allowVoice,
        boolean allowFiles,
        boolean allowGroupInvite,
        boolean receiveAllGroupMessages,
        Instant createdAt,
        Instant updatedAt
) {}
