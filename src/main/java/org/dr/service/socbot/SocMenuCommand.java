package org.dr.service.socbot;

import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.service.MessageService;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class SocMenuCommand implements SocBotCommand {

    private final MessageService messageService;

    @Override
    public boolean supports(SocBotCommandContext context) {
        String token = context.commandToken();
        return token.isEmpty()
                || "/start".equals(token)
                || "/help".equals(token)
                || "/menu".equals(token);
    }

    @Override
    public void execute(SocBotCommandContext context) {
        String text = """
                🛡️ ChatInLove Admin & SOC Bot

                Commands:
                • /status — Live server & user metrics
                • /soc — Recent security alerts (24h)
                • /blocked — Active banned IPs
                • /attackers — Top offending IPs (24h)
                • /ban <ip> [hours] — Ban an IP (default 24h)
                • /unban <ip> — Unban an IP
                • /purge [domain] — Purge spam bots (default example.com)

                Real-time HIGH/CRITICAL attack alerts are sent here automatically.""";

        List<List<InlineKeyboardButtonDto>> buttons = List.of(
                List.of(
                        new InlineKeyboardButtonDto("📊 Server Status", "/status"),
                        new InlineKeyboardButtonDto("🚨 SOC Alerts", "/soc")
                ),
                List.of(
                        new InlineKeyboardButtonDto("🚫 Blocked IPs", "/blocked"),
                        new InlineKeyboardButtonDto("🔥 Top Attackers", "/attackers")
                ),
                List.of(
                        new InlineKeyboardButtonDto("🧹 Purge @example.com", "/purge example.com")
                )
        );
        messageService.sendBotMessage(context.botUserId(), context.chatId(), text, buttons);
    }
}
