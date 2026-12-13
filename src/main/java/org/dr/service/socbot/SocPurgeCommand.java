package org.dr.service.socbot;

import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.service.MessageService;
import org.dr.service.SocSecurityService;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class SocPurgeCommand implements SocBotCommand {

    private final SocSecurityService socSecurityService;
    private final MessageService messageService;

    @Override
    public boolean supports(SocBotCommandContext context) {
        return "/purge".equals(context.commandToken());
    }

    @Override
    public void execute(SocBotCommandContext context) {
        String[] parts = context.parts();
        String domain = parts.length >= 2 ? parts[1] : "example.com";
        try {
            Map<String, Object> result = socSecurityService.purgeSpamUsersByDomain(
                    domain, context.adminEmail(), "system_bot");
            messageService.sendBotMessage(
                    context.botUserId(),
                    context.chatId(),
                    String.format("🧹 Purged %s spam account(s) for @%s (skipped: %s).",
                            result.get("deleted"), result.get("domain"), result.get("skipped")),
                    List.of(List.of(new InlineKeyboardButtonDto("📊 Server Status", "/status")))
            );
        } catch (Exception e) {
            messageService.sendBotMessage(context.botUserId(), context.chatId(), "⚠️ Purge failed: " + e.getMessage(), null);
        }
    }
}
