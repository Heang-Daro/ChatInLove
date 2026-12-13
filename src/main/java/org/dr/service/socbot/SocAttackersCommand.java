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
public class SocAttackersCommand implements SocBotCommand {

    private final SocSecurityService socSecurityService;
    private final MessageService messageService;

    @Override
    public boolean supports(SocBotCommandContext context) {
        return "/attackers".equals(context.commandToken());
    }

    @Override
    @SuppressWarnings("unchecked")
    public void execute(SocBotCommandContext context) {
        Map<String, Object> soc = socSecurityService.getSocSummary();
        List<Map<String, Object>> top = (List<Map<String, Object>>) soc.getOrDefault("topOffendingIps", List.of());

        StringBuilder sb = new StringBuilder("🔥 Top Offending IPs (Last 24h)\n\n");
        List<List<InlineKeyboardButtonDto>> buttons = new ArrayList<>();

        if (top.isEmpty()) {
            sb.append("✅ No suspicious IPs detected in the last 24 hours.");
        } else {
            int limit = Math.min(top.size(), 8);
            for (int i = 0; i < limit; i++) {
                Map<String, Object> o = top.get(i);
                String ip = String.valueOf(o.get("ipAddress"));
                boolean isBlocked = Boolean.TRUE.equals(o.get("blocked"));
                sb.append(i + 1).append(". ").append(ip)
                        .append(" — ").append(o.get("eventCount24h")).append(" events ")
                        .append(isBlocked ? "[BANNED]" : "[WATCH]")
                        .append("\n");
                if (i < 4) {
                    buttons.add(List.of(isBlocked
                            ? new InlineKeyboardButtonDto("✅ Unban " + ip, "soc_unban:" + ip)
                            : new InlineKeyboardButtonDto("🚫 Ban " + ip + " (24h)", "soc_ban:" + ip)));
                }
            }
        }

        buttons.add(List.of(new InlineKeyboardButtonDto("🚨 SOC Alerts", "/soc")));
        messageService.sendBotMessage(context.botUserId(), context.chatId(), sb.toString().trim(), buttons);
    }
}
