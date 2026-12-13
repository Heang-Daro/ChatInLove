package org.dr.service.socbot;

import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.service.MessageService;
import org.dr.service.SocSecurityService;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class SocBanCommand implements SocBotCommand {

    private static final String CALLBACK_PREFIX = "soc_ban:";

    private final SocSecurityService socSecurityService;
    private final MessageService messageService;

    @Override
    public boolean supports(SocBotCommandContext context) {
        return context.normalizedInput().startsWith(CALLBACK_PREFIX)
                || "/ban".equals(context.commandToken());
    }

    @Override
    public void execute(SocBotCommandContext context) {
        String raw = context.normalizedInput();
        String ip;
        Integer hours = 24;

        if (raw.startsWith(CALLBACK_PREFIX)) {
            ip = raw.substring(CALLBACK_PREFIX.length()).trim();
        } else {
            String[] parts = context.parts();
            if (parts.length < 2) {
                messageService.sendBotMessage(
                        context.botUserId(),
                        context.chatId(),
                        "Usage: /ban <ip> [hours]\nExample: /ban 27.109.114.52 24",
                        null
                );
                return;
            }
            ip = parts[1];
            if (parts.length >= 3) {
                if ("perm".equalsIgnoreCase(parts[2]) || "0".equals(parts[2])) {
                    hours = null;
                } else {
                    try {
                        hours = Integer.parseInt(parts[2]);
                    } catch (NumberFormatException ignored) {
                        hours = 24;
                    }
                }
            }
        }

        if (ip == null || ip.isBlank()) {
            messageService.sendBotMessage(context.botUserId(), context.chatId(), "⚠️ Please provide a valid IP address.", null);
            return;
        }

        String trimmedIp = ip.trim();
        socSecurityService.banIp(trimmedIp, "Manual ban via @system_bot", context.adminEmail(), hours);
        String durLabel = hours != null ? hours + "h" : "PERMANENT";
        messageService.sendBotMessage(
                context.botUserId(),
                context.chatId(),
                "🚫 Banned IP " + trimmedIp + " (" + durLabel + ").",
                List.of(List.of(
                        new InlineKeyboardButtonDto("✅ Undo (Unban " + trimmedIp + ")", "soc_unban:" + trimmedIp),
                        new InlineKeyboardButtonDto("🚫 Blocked IPs", "/blocked")
                ))
        );
    }
}
