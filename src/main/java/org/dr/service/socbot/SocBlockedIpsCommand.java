package org.dr.service.socbot;

import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.service.MessageService;
import org.dr.service.SocSecurityService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class SocBlockedIpsCommand implements SocBotCommand {

    private final SocSecurityService socSecurityService;
    private final MessageService messageService;

    @Override
    public boolean supports(SocBotCommandContext context) {
        return "/blocked".equals(context.commandToken());
    }

    @Override
    @SuppressWarnings("unchecked")
    public void execute(SocBotCommandContext context) {
        Map<String, Object> soc = socSecurityService.getSocSummary();
        List<Map<String, Object>> blocked = (List<Map<String, Object>>) soc.getOrDefault("blockedIps", List.of());

        StringBuilder sb = new StringBuilder("🚫 Active Blocked IPs (" + blocked.size() + ")\n\n");
        List<List<InlineKeyboardButtonDto>> buttons = new ArrayList<>();

        if (blocked.isEmpty()) {
            sb.append("No IPs are currently blocked.");
        } else {
            int limit = Math.min(blocked.size(), 10);
            for (int i = 0; i < limit; i++) {
                Map<String, Object> b = blocked.get(i);
                String ip = String.valueOf(b.get("ipAddress"));
                Object expires = b.get("expiresAt");
                sb.append(i + 1).append(". ").append(ip)
                        .append(" — ").append(b.get("reason"))
                        .append(expires != null ? " (until " + expires + ")" : " (PERMANENT)")
                        .append("\n");
                if (i < 4) {
                    buttons.add(List.of(new InlineKeyboardButtonDto("✅ Unban " + ip, "soc_unban:" + ip)));
                }
            }
        }

        buttons.add(List.of(new InlineKeyboardButtonDto("📊 Server Status", "/status")));
        messageService.sendBotMessage(context.botUserId(), context.chatId(), sb.toString().trim(), buttons);
    }
}
