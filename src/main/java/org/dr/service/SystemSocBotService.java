package org.dr.service;

import com.google.firebase.FirebaseApp;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.config.BotPlatformConfig;
import org.dr.dto.bot.BotIncomingMessageEvent;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.dto.bot.SocAlertEvent;
import org.dr.model.Bot;
import org.dr.model.User;
import org.dr.model.enums.CallSessionStatus;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.LiveLocationStatus;
import org.dr.model.enums.SecuritySeverity;
import org.dr.repository.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Built-in native SOC & Admin Operations handler for {@code @system_bot}.
 * <ul>
 *   <li>Pushes real-time HIGH/CRITICAL SOC attack alerts directly to Admin users inside ChatInLove
 *       (with 60-second anti-flood throttling and one-tap Ban/Unban inline buttons).</li>
 *   <li>Handles interactive admin commands ({@code /start}, {@code /status}, {@code /soc},
 *       {@code /blocked}, {@code /attackers}, {@code /ban}, {@code /unban}, {@code /purge})
 *       natively without needing any external webhook server.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SystemSocBotService {

    private static final Duration ALERT_COOLDOWN = Duration.ofSeconds(60);
    private static final List<CallSessionStatus> OPEN_CALL_STATUSES =
            List.of(CallSessionStatus.RINGING, CallSessionStatus.ACTIVE);

    private final BotRepository botRepository;
    private final UserRepository userRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final CallSessionRepository callSessionRepository;
    private final GroupCallSessionRepository groupCallSessionRepository;
    private final LiveLocationSessionRepository liveLocationSessionRepository;
    private final PresenceService presenceService;
    private final SocSecurityService socSecurityService;
    private final MessageService messageService;

    @Value("${app.bots.system-soc-bot-username:system_bot}")
    private String systemSocBotUsername = "system_bot";

    private final Map<String, Instant> alertCooldowns = new ConcurrentHashMap<>();

    public boolean isSystemSocBot(Bot bot) {
        if (bot == null || bot.getBotUser() == null || bot.getBotUser().getUsername() == null) {
            return false;
        }
        String target = (systemSocBotUsername == null || systemSocBotUsername.isBlank())
                ? "system_bot"
                : systemSocBotUsername.trim();
        return target.equalsIgnoreCase(bot.getBotUser().getUsername());
    }

    // ── Real-time Push Alerts on HIGH / CRITICAL SOC Events ────────────────────

    @Async(BotPlatformConfig.BOT_DISPATCH_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSocAlert(SocAlertEvent alert) {
        pushSocAlertToAdmins(alert);
    }

    public void pushSocAlertToAdmins(SocAlertEvent alert) {
        if (alert == null) return;
        if (alert.severity() != SecuritySeverity.HIGH && alert.severity() != SecuritySeverity.CRITICAL) {
            return;
        }

        // Throttle repeated alerts for the same (eventType, IP) to prevent chat flooding during an attack
        String dedupKey = alert.eventType() + ":" + (alert.ipAddress() != null ? alert.ipAddress() : "none");
        Instant now = Instant.now();
        Instant lastSent = alertCooldowns.get(dedupKey);
        if (lastSent != null && lastSent.plus(ALERT_COOLDOWN).isAfter(now)) {
            return;
        }
        alertCooldowns.put(dedupKey, now);
        if (alertCooldowns.size() > 500) {
            alertCooldowns.entrySet().removeIf(e -> e.getValue().plus(ALERT_COOLDOWN).isBefore(now));
        }

        String targetUsername = (systemSocBotUsername == null || systemSocBotUsername.isBlank())
                ? "system_bot"
                : systemSocBotUsername.trim();
        Optional<Bot> botOpt = botRepository.findByBotUsernameIgnoreCase(targetUsername);
        if (botOpt.isEmpty() || !botOpt.get().isActive()) {
            return;
        }

        List<User> admins = socSecurityService.resolveAdminUsers();
        if (admins.isEmpty()) {
            return;
        }

        String botUserId = botOpt.get().getBotUser().getId();
        String text = formatAlertMessage(alert);
        List<List<InlineKeyboardButtonDto>> buttons = buildAlertButtons(alert);

        for (User admin : admins) {
            try {
                messageService.sendBotMessage(botUserId, admin.getId(), text, buttons);
            } catch (Exception e) {
                log.warn("[SystemSocBot] Failed to send SOC alert to admin {}: {}", admin.getEmail(), e.getMessage());
            }
        }
    }

    // ── Interactive Admin Command Handling ─────────────────────────────────────

    public boolean handleSystemBotMessage(Bot bot, BotIncomingMessageEvent event) {
        if (!isSystemSocBot(bot) || event == null) {
            return false;
        }

        String targetChatId = event.conversationType() == ConversationType.GROUP
                ? event.conversationId()
                : event.senderId();
        String botUserId = bot.getBotUser().getId();

        User sender = userRepository.findById(event.senderId()).orElse(null);
        if (!socSecurityService.isAdminUser(sender)) {
            messageService.sendBotMessage(
                    botUserId,
                    targetChatId,
                    "⛔ Admin access only. Configure ADMIN_EMAILS to use @system_bot SOC controls.",
                    null
            );
            return true;
        }

        String rawInput = (event.callbackData() != null && !event.callbackData().isBlank())
                ? event.callbackData().trim()
                : (event.text() != null ? event.text().trim() : "");

        if (rawInput.isEmpty() || matchesAny(rawInput, "/start", "/help", "/menu")) {
            sendMenu(botUserId, targetChatId);
            return true;
        }

        if (rawInput.startsWith("soc_ban:")) {
            String ip = rawInput.substring("soc_ban:".length()).trim();
            handleBanCommand(botUserId, targetChatId, sender.getEmail(), ip, 24);
            return true;
        }
        if (rawInput.startsWith("soc_unban:")) {
            String ip = rawInput.substring("soc_unban:".length()).trim();
            handleUnbanCommand(botUserId, targetChatId, sender.getEmail(), ip);
            return true;
        }

        String[] parts = rawInput.split("\\s+");
        String cmd = parts[0].toLowerCase(Locale.ROOT);

        switch (cmd) {
            case "/status" -> sendServerStatus(botUserId, targetChatId);
            case "/soc", "/alerts" -> sendRecentSocAlerts(botUserId, targetChatId);
            case "/blocked" -> sendBlockedIps(botUserId, targetChatId);
            case "/attackers" -> sendTopAttackers(botUserId, targetChatId);
            case "/ban" -> {
                if (parts.length < 2) {
                    messageService.sendBotMessage(botUserId, targetChatId,
                            "Usage: /ban <ip> [hours]\nExample: /ban 27.109.114.52 24", null);
                } else {
                    Integer hours = 24;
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
                    handleBanCommand(botUserId, targetChatId, sender.getEmail(), parts[1], hours);
                }
            }
            case "/unban" -> {
                if (parts.length < 2) {
                    messageService.sendBotMessage(botUserId, targetChatId,
                            "Usage: /unban <ip>\nExample: /unban 27.109.114.52", null);
                } else {
                    handleUnbanCommand(botUserId, targetChatId, sender.getEmail(), parts[1]);
                }
            }
            case "/purge" -> {
                String domain = parts.length >= 2 ? parts[1] : "example.com";
                handlePurgeCommand(botUserId, targetChatId, sender.getEmail(), domain);
            }
            default -> sendMenu(botUserId, targetChatId);
        }

        return true;
    }

    private void sendMenu(String botUserId, String chatId) {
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
        messageService.sendBotMessage(botUserId, chatId, text, buttons);
    }

    private void sendServerStatus(String botUserId, String chatId) {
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
        messageService.sendBotMessage(botUserId, chatId, text, buttons);
    }

    @SuppressWarnings("unchecked")
    private void sendRecentSocAlerts(String botUserId, String chatId) {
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
        messageService.sendBotMessage(botUserId, chatId, sb.toString().trim(), buttons);
    }

    @SuppressWarnings("unchecked")
    private void sendBlockedIps(String botUserId, String chatId) {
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
        messageService.sendBotMessage(botUserId, chatId, sb.toString().trim(), buttons);
    }

    @SuppressWarnings("unchecked")
    private void sendTopAttackers(String botUserId, String chatId) {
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
        messageService.sendBotMessage(botUserId, chatId, sb.toString().trim(), buttons);
    }

    private void handleBanCommand(String botUserId, String chatId, String adminEmail, String ip, Integer hours) {
        if (ip == null || ip.isBlank()) {
            messageService.sendBotMessage(botUserId, chatId, "⚠️ Please provide a valid IP address.", null);
            return;
        }
        socSecurityService.banIp(ip.trim(), "Manual ban via @system_bot", adminEmail, hours);
        String durLabel = hours != null ? hours + "h" : "PERMANENT";
        messageService.sendBotMessage(
                botUserId,
                chatId,
                "🚫 Banned IP " + ip.trim() + " (" + durLabel + ").",
                List.of(List.of(
                        new InlineKeyboardButtonDto("✅ Undo (Unban " + ip.trim() + ")", "soc_unban:" + ip.trim()),
                        new InlineKeyboardButtonDto("🚫 Blocked IPs", "/blocked")
                ))
        );
    }

    private void handleUnbanCommand(String botUserId, String chatId, String adminEmail, String ip) {
        if (ip == null || ip.isBlank()) {
            messageService.sendBotMessage(botUserId, chatId, "⚠️ Please provide a valid IP address.", null);
            return;
        }
        boolean removed = socSecurityService.unbanIp(ip.trim(), adminEmail);
        String msg = removed
                ? "✅ Unbanned IP " + ip.trim() + "."
                : "ℹ️ IP " + ip.trim() + " was not in the active blocklist.";
        messageService.sendBotMessage(
                botUserId,
                chatId,
                msg,
                List.of(List.of(new InlineKeyboardButtonDto("🚫 Blocked IPs", "/blocked")))
        );
    }

    private void handlePurgeCommand(String botUserId, String chatId, String adminEmail, String domain) {
        try {
            Map<String, Object> result = socSecurityService.purgeSpamUsersByDomain(domain, adminEmail, "system_bot");
            messageService.sendBotMessage(
                    botUserId,
                    chatId,
                    String.format("🧹 Purged %s spam account(s) for @%s (skipped: %s).",
                            result.get("deleted"), result.get("domain"), result.get("skipped")),
                    List.of(List.of(new InlineKeyboardButtonDto("📊 Server Status", "/status")))
            );
        } catch (Exception e) {
            messageService.sendBotMessage(botUserId, chatId, "⚠️ Purge failed: " + e.getMessage(), null);
        }
    }

    private String formatAlertMessage(SocAlertEvent alert) {
        String icon = alert.severity() == SecuritySeverity.CRITICAL ? "🚨" : "⚠️";
        StringBuilder sb = new StringBuilder();
        sb.append(icon).append(" SOC ALERT [").append(alert.severity()).append("]\n");
        sb.append("• Event: ").append(alert.eventType()).append("\n");
        if (alert.ipAddress() != null && !alert.ipAddress().isBlank()) {
            sb.append("• IP: ").append(alert.ipAddress()).append("\n");
        }
        if (alert.email() != null && !alert.email().isBlank()) {
            sb.append("• Email: ").append(alert.email()).append("\n");
        }
        if (alert.path() != null && !alert.path().isBlank()) {
            sb.append("• Path: ").append(alert.path()).append("\n");
        }
        if (alert.details() != null && !alert.details().isBlank()) {
            sb.append("• Details: ").append(alert.details()).append("\n");
        }
        sb.append("• Time (UTC): ").append(alert.createdAt());
        return sb.toString();
    }

    private List<List<InlineKeyboardButtonDto>> buildAlertButtons(SocAlertEvent alert) {
        List<List<InlineKeyboardButtonDto>> rows = new ArrayList<>();
        if (alert.ipAddress() != null && !alert.ipAddress().isBlank() && !"unknown".equals(alert.ipAddress())) {
            String ip = alert.ipAddress();
            boolean blocked = socSecurityService.isIpBlocked(ip);
            rows.add(List.of(blocked
                    ? new InlineKeyboardButtonDto("✅ Unban " + ip, "soc_unban:" + ip)
                    : new InlineKeyboardButtonDto("🚫 Ban " + ip + " (24h)", "soc_ban:" + ip)));
        }
        rows.add(List.of(
                new InlineKeyboardButtonDto("🚨 SOC Alerts", "/soc"),
                new InlineKeyboardButtonDto("📊 Server Status", "/status")
        ));
        return rows;
    }

    private static boolean matchesAny(String input, String... commands) {
        for (String c : commands) {
            if (input.equalsIgnoreCase(c)) return true;
        }
        return false;
    }

    private static String formatUptime(long sec) {
        long d = sec / 86400;
        long h = (sec % 86400) / 3600;
        long m = (sec % 3600) / 60;
        return d > 0 ? String.format("%dd %dh %dm", d, h, m) : String.format("%dh %dm", h, m);
    }
}
