package org.dr.dto.bot;

/**
 * Request payload for {@code POST /api/dashboard/my-bots/{botId}} allowing an Admin
 * to configure official flags and capabilities on their own bots from the Dashboard.
 */
public record AdminOwnBotConfigRequest(
        Boolean isActive,
        Boolean isOfficial,
        Boolean isVerified,
        Boolean isFeatured,
        Boolean receiveAllGroupMessages,
        Boolean allowVoice,
        Boolean allowFiles,
        Boolean allowCalls,
        Boolean allowGroupInvite
) {}
