package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.config.BotPlatformConfig;
import org.dr.dto.bot.AuthActivityAlertEvent;
import org.dr.model.Bot;
import org.dr.model.User;
import org.dr.repository.BotRepository;
import org.dr.repository.UserRepository;
import org.dr.service.notification.AdminAuthAlertLocalizer;
import org.dr.service.notification.SupportedLanguage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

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

        for (String targetChatId : recipients) {
            try {
                SupportedLanguage lang = resolveRecipientLanguage(targetChatId);
                String alertText = formatAlertMessage(event, lang);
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

    private SupportedLanguage resolveRecipientLanguage(String targetChatId) {
        if (targetChatId == null || targetChatId.isBlank()) {
            return SupportedLanguage.EN;
        }
        String savedLanguage = userRepository.findById(targetChatId)
                .map(User::getPreferredLanguage)
                .orElse(null);
        return SupportedLanguage.resolve(savedLanguage, null);
    }

    static String formatAlertMessage(AuthActivityAlertEvent event) {
        return AdminAuthAlertLocalizer.format(event, SupportedLanguage.EN);
    }

    static String formatAlertMessage(AuthActivityAlertEvent event, SupportedLanguage language) {
        return AdminAuthAlertLocalizer.format(event, language);
    }
}
