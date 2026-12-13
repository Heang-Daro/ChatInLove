package org.dr.service.socbot;

import com.google.firebase.FirebaseApp;
import lombok.RequiredArgsConstructor;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.model.enums.CallSessionStatus;
import org.dr.model.enums.LiveLocationStatus;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.LiveLocationSessionRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.UserRepository;
import org.dr.service.MessageService;
import org.dr.service.PresenceService;
import org.dr.service.SocSecurityService;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class SocStatusCommand implements SocBotCommand {

    private static final List<CallSessionStatus> OPEN_CALL_STATUSES =
            List.of(CallSessionStatus.RINGING, CallSessionStatus.ACTIVE);

    private final UserRepository userRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final CallSessionRepository callSessionRepository;
    private final GroupCallSessionRepository groupCallSessionRepository;
    private final LiveLocationSessionRepository liveLocationSessionRepository;
    private final PresenceService presenceService;
    private final SocSecurityService socSecurityService;
    private final MessageService messageService;

    @Override
    public boolean supports(SocBotCommandContext context) {
        return "/status".equals(context.commandToken());
    }

    @Override
    public void execute(SocBotCommandContext context) {
        Instant now = Instant.now();
        long totalUsers = userRepository.count();
        int onlineUsers = presenceService.onlineUserIds().size();
        long totalConversations = conversationRepository.count();
        long totalMessages = messageRepository.count();
        int activePrivateCalls = callSessionRepository.findByStatuses(OPEN_CALL_STATUSES).size();
        long activeGroupCalls = groupCallSessionRepository.findAll().stream()
                .filter(g -> g.getStatus() == CallSessionStatus.RINGING || g.getStatus() == CallSessionStatus.ACTIVE)
                .count();
        long activeLiveLocs = liveLocationSessionRepository
                .findByStatusAndExpiresAtLessThanEqual(LiveLocationStatus.ACTIVE, now.plusSeconds(365L * 24 * 3600))
                .stream()
                .filter(s -> s.getExpiresAt().isAfter(now))
                .count();
        boolean fcmReady = !FirebaseApp.getApps().isEmpty();
        long uptimeSec = ManagementFactory.getRuntimeMXBean().getUptime() / 1000L;

        Map<String, Object> soc = socSecurityService.getSocSummary();
        String text = String.format(
                "📊 Server Status Snapshot\n" +
                "• Uptime: %s | FCM: %s\n" +
                "• Users: %d total (%d online)\n" +
                "• Active Calls: %d private, %d group\n" +
                "• Live Locations: %d active\n" +
                "• Messages: %d (%d conversations)\n" +
                "• SOC Alerts (24h): %s (%s high/critical)\n" +
                "• Active Banned IPs: %s",
                formatUptime(uptimeSec),
                fcmReady ? "READY" : "DISABLED",
                totalUsers, onlineUsers,
                activePrivateCalls, activeGroupCalls,
                activeLiveLocs,
                totalMessages, totalConversations,
                soc.get("events24h"), soc.get("highCriticalAlerts24h"),
                soc.get("activeBlockedIpsCount")
        );

        List<List<InlineKeyboardButtonDto>> buttons = List.of(
                List.of(
                        new InlineKeyboardButtonDto("🔄 Refresh Status", "/status"),
                        new InlineKeyboardButtonDto("🚨 SOC Alerts", "/soc")
                )
        );
        messageService.sendBotMessage(context.botUserId(), context.chatId(), text, buttons);
    }

    private static String formatUptime(long sec) {
        long d = sec / 86400;
        long h = (sec % 86400) / 3600;
        long m = (sec % 3600) / 60;
        return d > 0 ? String.format("%dd %dh %dm", d, h, m) : String.format("%dh %dm", h, m);
    }
}
