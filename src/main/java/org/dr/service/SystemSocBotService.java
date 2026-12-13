package org.dr.service;

import lombok.extern.slf4j.Slf4j;
import org.dr.config.BotPlatformConfig;
import org.dr.dto.bot.BotIncomingMessageEvent;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.dto.bot.SocAlertEvent;
import org.dr.model.Bot;
import org.dr.model.User;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.SecuritySeverity;
import org.dr.repository.BotRepository;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.LiveLocationSessionRepository;
import org.dr.repository.MessageRepository;
import org.dr.repository.UserRepository;
import org.dr.service.socbot.SocAlertsCommand;
import org.dr.service.socbot.SocAttackersCommand;
import org.dr.service.socbot.SocBanCommand;
import org.dr.service.socbot.SocBlockedIpsCommand;
import org.dr.service.socbot.SocBotCommand;
import org.dr.service.socbot.SocBotCommandContext;
import org.dr.service.socbot.SocMenuCommand;
import org.dr.service.socbot.SocPurgeCommand;
import org.dr.service.socbot.SocStatusCommand;
import org.dr.service.socbot.SocUnbanCommand;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Built-in native SOC & Admin Operations coordinator for {@code @system_bot}.
 * <ul>
 *   <li>Pushes real-time HIGH/CRITICAL SOC attack alerts directly to Admin users inside ChatInLove
 *       (with 60-second anti-flood throttling and one-tap Ban/Unban inline buttons).</li>
 *   <li>Dispatches interactive admin commands to {@link SocBotCommand} implementations (Command Pattern).</li>
 * </ul>
 */
@Service
@Slf4j
public class SystemSocBotService {

    private static final Duration ALERT_COOLDOWN = Duration.ofSeconds(60);

    private final BotRepository botRepository;
    private final UserRepository userRepository;
    private final SocSecurityService socSecurityService;
    private final MessageService messageService;
    private final List<SocBotCommand> commands;
    private final SocBotCommand fallbackMenuCommand;

    @Value("${app.bots.system-soc-bot-username:system_bot}")
    private String systemSocBotUsername = "system_bot";

    private final Map<String, Instant> alertCooldowns = new ConcurrentHashMap<>();

    @Autowired
    public SystemSocBotService(
            BotRepository botRepository,
            UserRepository userRepository,
            SocSecurityService socSecurityService,
            MessageService messageService,
            List<SocBotCommand> commands,
            SocMenuCommand fallbackMenuCommand) {
        this.botRepository = botRepository;
        this.userRepository = userRepository;
        this.socSecurityService = socSecurityService;
        this.messageService = messageService;
        this.commands = commands != null ? List.copyOf(commands) : List.of();
        this.fallbackMenuCommand = fallbackMenuCommand != null
                ? fallbackMenuCommand
                : new SocMenuCommand(messageService);
    }

    /**
     * Backwards-compatible constructor for tests instantiating {@link SystemSocBotService} manually.
     */
    public SystemSocBotService(
            BotRepository botRepository,
            UserRepository userRepository,
            ConversationRepository conversationRepository,
            MessageRepository messageRepository,
            CallSessionRepository callSessionRepository,
            GroupCallSessionRepository groupCallSessionRepository,
            LiveLocationSessionRepository liveLocationSessionRepository,
            PresenceService presenceService,
            SocSecurityService socSecurityService,
            MessageService messageService) {
        this.botRepository = botRepository;
        this.userRepository = userRepository;
        this.socSecurityService = socSecurityService;
        this.messageService = messageService;
        SocMenuCommand menuCommand = new SocMenuCommand(messageService);
        this.fallbackMenuCommand = menuCommand;
        this.commands = List.of(
                menuCommand,
                new SocStatusCommand(
                        userRepository,
                        conversationRepository,
                        messageRepository,
                        callSessionRepository,
                        groupCallSessionRepository,
                        liveLocationSessionRepository,
                        presenceService,
                        socSecurityService,
                        messageService
                ),
                new SocAlertsCommand(socSecurityService, messageService),
                new SocBlockedIpsCommand(socSecurityService, messageService),
                new SocAttackersCommand(socSecurityService, messageService),
                new SocBanCommand(socSecurityService, messageService),
                new SocUnbanCommand(socSecurityService, messageService),
                new SocPurgeCommand(socSecurityService, messageService)
        );
    }

    public boolean isSystemSocBot(Bot bot) {
        return bot != null && bot.isSystem();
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

        Optional<Bot> botOpt = botRepository.findByIsSystemTrueWithUser();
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

    // ── Interactive Admin Command Dispatch ─────────────────────────────────────

    public boolean handleSystemBotMessage(Bot bot, BotIncomingMessageEvent event) {
        if (!isSystemSocBot(bot) || event == null) {
            return false;
        }

        // SOC bot stays completely silent in group conversations
        if (event.conversationType() == ConversationType.GROUP) {
            return true;
        }

        String targetChatId = event.senderId();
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

        SocBotCommandContext context = new SocBotCommandContext(botUserId, targetChatId, sender.getEmail(), rawInput);
        SocBotCommand handler = commands.stream()
                .filter(c -> c.supports(context))
                .findFirst()
                .orElse(fallbackMenuCommand);

        handler.execute(context);
        return true;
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
}
