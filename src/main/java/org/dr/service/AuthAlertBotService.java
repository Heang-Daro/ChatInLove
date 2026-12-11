package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.config.BotPlatformConfig;
import org.dr.dto.bot.AuthActivityAlertEvent;
import org.dr.model.Bot;
import org.dr.model.User;
import org.dr.repository.BotRepository;
import org.dr.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Sends real-time in-app bot notifications whenever a user registers or logs in,
 * using the bot identified by {@code app.bots.auth-alert-bot-token} ({@code AUTH_ALERT_BOT_TOKEN}).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AuthAlertBotService {

    private final BotRepository botRepository;
    private final UserRepository userRepository;
    private final SocSecurityService socSecurityService;
    private final MessageService messageService;

    @Value("${app.bots.auth-alert-bot-token:}")
    private String authAlertBotToken;

    @Value("${app.bots.auth-alert-chat-ids:}")
    private String authAlertChatIds;

    @Async(BotPlatformConfig.BOT_DISPATCH_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAuthActivity(AuthActivityAlertEvent event) {
        notifyAuthActivity(event);
    }

    /**
     * Dispatches a formatted registration/login alert via the configured alert bot.
     * Safe to invoke synchronously in tests or asynchronously on commit.
     */
    public void notifyAuthActivity(AuthActivityAlertEvent event) {
        if (event == null || authAlertBotToken == null || authAlertBotToken.isBlank()) {
            return;
        }

        Optional<Bot> botOpt;
        try {
            String tokenHash = BotService.hashToken(authAlertBotToken.trim());
            botOpt = botRepository.findByBotTokenHashWithUser(tokenHash);
        } catch (Exception e) {
            log.warn("[AuthAlertBot] Could not resolve alert bot: {}", e.getMessage());
            return;
        }

        if (botOpt.isEmpty()) {
            log.warn("[AuthAlertBot] Configured auth alert bot was not found in database");
            return;
        }

        Bot bot = botOpt.get();
        if (!bot.isActive() || bot.getBotUser() == null) {
            log.debug("[AuthAlertBot] Skipping alert because bot {} is inactive", bot.getId());
            return;
        }

        String botUserId = bot.getBotUser().getId();
        Set<String> recipients = resolveRecipients(bot.getBotUser(), botUserId);
        if (recipients.isEmpty()) {
            log.debug("[AuthAlertBot] No target owner/admin recipients found for bot {}", bot.getId());
            return;
        }

        String alertText = formatAlertMessage(event);
        for (String targetChatId : recipients) {
            try {
                messageService.sendBotMessage(botUserId, targetChatId, alertText, null);
            } catch (Exception e) {
                log.warn("[AuthAlertBot] Failed to deliver {} alert via @{} to target={}: {}",
                        event.eventType(), bot.getBotUser().getUsername(), targetChatId, e.getMessage());
            }
        }
    }

    private Set<String> resolveRecipients(User botUser, String botUserId) {
        Set<String> targets = new LinkedHashSet<>();

        if (authAlertChatIds != null && !authAlertChatIds.isBlank()) {
            Arrays.stream(authAlertChatIds.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty() && !s.equals(botUserId))
                    .forEach(targets::add);
            return targets;
        }

        // Always notify the creator/owner of the configured bot
        String ownerId = botUser.getOwnerId();
        if (ownerId != null && !ownerId.isBlank() && !ownerId.equals(botUserId)) {
            userRepository.findById(ownerId)
                    .filter(u -> !u.isBot())
                    .ifPresent(u -> targets.add(u.getId()));
        }

        // Also notify all active admin accounts (deduplicated via LinkedHashSet)
        for (User admin : socSecurityService.resolveAdminUsers()) {
            if (admin != null && !admin.isBot() && !botUserId.equals(admin.getId())) {
                targets.add(admin.getId());
            }
        }

        return targets;
    }

    static String formatAlertMessage(AuthActivityAlertEvent event) {
        boolean isRegister = event.eventType() == AuthActivityAlertEvent.EventType.REGISTER;
        String header = isRegister ? "🆕 New Account Registered" : "🔐 Account Login";
        StringBuilder sb = new StringBuilder();
        sb.append(header).append("\n");

        String username = safeField(event.username(), "Unknown");
        String email = safeField(event.email(), "—");
        sb.append("• User: ").append(username).append(" (").append(email).append(")\n");

        if (event.provider() != null && !event.provider().isBlank()) {
            sb.append("• Provider: ").append(event.provider().trim()).append("\n");
        }
        if (event.ipAddress() != null && !event.ipAddress().isBlank()) {
            sb.append("• IP: ").append(event.ipAddress().trim()).append("\n");
        }

        String device = formatDevice(event.deviceType(), event.deviceName());
        if (device != null) {
            sb.append("• Device: ").append(device).append("\n");
        }

        String location = formatLocation(event.city(), event.country());
        if (location != null) {
            sb.append("• Location: ").append(location).append("\n");
        }

        Instant ts = event.occurredAt() != null ? event.occurredAt() : Instant.now();
        sb.append("• Time (UTC): ").append(ts);
        return sb.toString();
    }

    private static String formatDevice(String deviceType, String deviceName) {
        boolean hasType = deviceType != null && !deviceType.isBlank();
        boolean hasName = deviceName != null && !deviceName.isBlank();
        if (hasType && hasName) {
            return deviceType.trim() + " (" + deviceName.trim() + ")";
        }
        if (hasName) return deviceName.trim();
        if (hasType) return deviceType.trim();
        return null;
    }

    private static String formatLocation(String city, String country) {
        boolean hasCity = city != null && !city.isBlank();
        boolean hasCountry = country != null && !country.isBlank();
        if (hasCity && hasCountry) {
            return city.trim() + ", " + country.trim();
        }
        if (hasCountry) return country.trim();
        if (hasCity) return city.trim();
        return null;
    }

    private static String safeField(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }
}
