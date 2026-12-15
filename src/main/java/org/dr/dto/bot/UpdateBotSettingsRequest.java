package org.dr.dto.bot;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

import java.util.List;

public record UpdateBotSettingsRequest(
        @Size(min = 2, max = 120, message = "Bot name must be between 2 and 120 characters")
        String name,

        @Size(max = 1000, message = "Description must be at most 1000 characters")
        String description,

        @Size(max = 2048, message = "Webhook URL must be at most 2048 characters")
        String webhookUrl,

        @Size(max = 255, message = "Webhook secret must be at most 255 characters")
        String webhookSecret,

        List<@Valid BotCommandDto> commands,

        List<@Valid BotAutoReplyRuleDto> autoReplyRules,

        Boolean isActive,
        Boolean allowCalls,
        Boolean allowVoice,
        Boolean allowFiles,
        Boolean allowGroupInvite,
        Boolean receiveAllGroupMessages
) {
    public UpdateBotSettingsRequest(
            String name,
            String description,
            String webhookUrl,
            String webhookSecret,
            List<BotCommandDto> commands,
            List<BotAutoReplyRuleDto> autoReplyRules,
            Boolean isActive) {
        this(name, description, webhookUrl, webhookSecret, commands, autoReplyRules, isActive, null, null, null, null, null);
    }

    public UpdateBotSettingsRequest(
            String name,
            String description,
            String webhookUrl,
            String webhookSecret,
            List<BotCommandDto> commands,
            List<BotAutoReplyRuleDto> autoReplyRules,
            Boolean isActive,
            Boolean allowCalls,
            Boolean allowVoice,
            Boolean allowFiles,
            Boolean allowGroupInvite) {
        this(name, description, webhookUrl, webhookSecret, commands, autoReplyRules, isActive, allowCalls, allowVoice, allowFiles, allowGroupInvite, null);
    }
}
