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
public class SocAlertsCommand implements SocBotCommand {

    private final SocSecurityService socSecurityService;
    private final MessageService messageService;

    @Override
    public boolean supports(SocBotCommandContext context) {
        String token = context.commandToken();
        return "/soc".equals(token) || "/alerts".equals(token);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void execute(SocBotCommandContext context) {
        Map<String, Object> soc = socSecurityService.getSocSummary();
        List<Map<String, Object>> events = (List<Map<String, Object>>) soc.getOrDefault("recentEvents", List.of());

        StringBuilder sb = new StringBuilder();
        sb.append("🚨 Recent SOC Events (24h: ")
                .append(soc.get("events24h"))
                .append(", High/Crit: ")
                .append(soc.get("highCriticalAlerts24h"))
                .append(")\n\n");

        if (events.isEmpty()) {
            sb.append("✅ All clear — no security events recorded.");
        } else {
            int limit = Math.min(events.size(), 8);
            for (int i = 0; i < limit; i++) {
                Map<String, Object> e = events.get(i);
                sb.append(i + 1).append(". [").append(e.get("severity")).append("] ")
                        .append(e.get("eventType"));
                String ip = String.valueOf(e.getOrDefault("ipAddress", ""));
                if (!ip.isBlank()) sb.append(" | IP: ").append(ip);
                String email = String.valueOf(e.getOrDefault("email", ""));
                if (!email.isBlank()) sb.append(" | ").append(email);
                sb.append("\n");
            }
        }

        List<List<InlineKeyboardButtonDto>> buttons = List.of(
                List.of(
                        new InlineKeyboardButtonDto("🔥 Top Attackers", "/attackers"),
                        new InlineKeyboardButtonDto("🚫 Blocked IPs", "/blocked")
                )
        );
        messageService.sendBotMessage(context.botUserId(), context.chatId(), sb.toString().trim(), buttons);
    }
}
