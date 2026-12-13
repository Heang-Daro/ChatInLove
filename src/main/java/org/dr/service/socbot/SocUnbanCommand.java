package org.dr.service.socbot;

import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.service.MessageService;
import org.dr.service.SocSecurityService;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class SocUnbanCommand implements SocBotCommand {

    private static final String CALLBACK_PREFIX = "soc_unban:";

    private final SocSecurityService socSecurityService;
    private final MessageService messageService;

    @Override
    public boolean supports(SocBotCommandContext context) {
        return context.normalizedInput().startsWith(CALLBACK_PREFIX)
                || "/unban".equals(context.commandToken());
    }

    @Override
    public void execute(SocBotCommandContext context) {
        String raw = context.normalizedInput();
        String ip;

        if (raw.startsWith(CALLBACK_PREFIX)) {
            ip = raw.substring(CALLBACK_PREFIX.length()).trim();
        } else {
            String[] parts = context.parts();
            if (parts.length < 2) {
                messageService.sendBotMessage(
                        context.botUserId(),
                        context.chatId(),
                        "Usage: /unban <ip>\nExample: /unban 27.109.114.52",
                        null
                );
                return;
            }
            ip = parts[1];
        }

        if (ip == null || ip.isBlank()) {
            messageService.sendBotMessage(context.botUserId(), context.chatId(), "⚠️ Please provide a valid IP address.", null);
            return;
        }

        String trimmedIp = ip.trim();
        boolean removed = socSecurityService.unbanIp(trimmedIp, context.adminEmail());
        String msg = removed
                ? "✅ Unbanned IP " + trimmedIp + "."
                : "ℹ️ IP " + trimmedIp + " was not in the active blocklist.";
        messageService.sendBotMessage(
                context.botUserId(),
                context.chatId(),
                msg,
                List.of(List.of(new InlineKeyboardButtonDto("🚫 Blocked IPs", "/blocked")))
        );
    }
}
