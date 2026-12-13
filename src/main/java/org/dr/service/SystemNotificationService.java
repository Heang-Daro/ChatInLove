package org.dr.service;

import lombok.extern.slf4j.Slf4j;
import org.dr.config.BotPlatformConfig;
import org.dr.dto.bot.AuthActivityAlertEvent;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.model.Bot;
import org.dr.model.User;
import org.dr.repository.BotRepository;
import org.dr.repository.UserRepository;
import org.dr.service.notification.LoginNotificationLocalizer;
import org.dr.service.notification.SupportedLanguage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.Optional;

/**
 * Sends official {@code In Love} system notifications to users inside a read-only
 * conversation (e.g., new login alerts), ensuring push notifications are delivered
 * only to the user's OTHER active devices and never to the newly logged-in device (SRP).
 */
@Service
@Slf4j
public class SystemNotificationService {

    private final BotRepository botRepository;
    private final MessageService messageService;
    private final UserRepository userRepository;

    @Autowired
    public SystemNotificationService(BotRepository botRepository,
                                     MessageService messageService,
                                     UserRepository userRepository) {
        this.botRepository = botRepository;
        this.messageService = messageService;
        this.userRepository = userRepository;
    }

    /** Backwards-compatible constructor for tests that instantiate without UserRepository. */
    public SystemNotificationService(BotRepository botRepository, MessageService messageService) {
        this(botRepository, messageService, null);
    }

    @Async(BotPlatformConfig.BOT_DISPATCH_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAuthActivity(AuthActivityAlertEvent event) {
        notifyUserOnLogin(event);
    }

    public void notifyUserOnLogin(AuthActivityAlertEvent event) {
        if (event == null || event.eventType() != AuthActivityAlertEvent.EventType.LOGIN) {
            return;
        }
        if (event.userId() == null || event.userId().isBlank()) {
            return;
        }

        Optional<Bot> officialBotOpt = botRepository.findByIsOfficialTrueWithUser();
        if (officialBotOpt.isEmpty() || !officialBotOpt.get().isActive() || officialBotOpt.get().getBotUser() == null) {
            log.debug("[SystemNotification] Official In Love bot not active/provisioned; skipping user login alert");
            return;
        }

        String officialBotUserId = officialBotOpt.get().getBotUser().getId();
        if (officialBotUserId.equals(event.userId())) {
            return;
        }

        SupportedLanguage language = resolveUserLanguage(event);
        LoginNotificationLocalizer.LocalizedLoginAlert alert = LoginNotificationLocalizer.format(event, language);
        List<List<InlineKeyboardButtonDto>> buttons = buildActionButtons(
                event.deviceSessionId(),
                alert.confirmButtonLabel(),
                alert.logoutButtonLabel()
        );

        try {
            messageService.sendBotMessageExcludingDevice(
                    officialBotUserId,
                    event.userId(),
                    alert.message(),
                    buttons,
                    event.deviceSessionId()
            );
        } catch (Exception e) {
            log.warn("[SystemNotification] Failed to deliver login notification to user {}: {}",
                    event.userId(), e.getMessage());
        }
    }

    private SupportedLanguage resolveUserLanguage(AuthActivityAlertEvent event) {
        String savedLanguage = null;
        if (userRepository != null) {
            savedLanguage = userRepository.findById(event.userId())
                    .map(User::getPreferredLanguage)
                    .orElse(null);
        }
        return SupportedLanguage.resolve(savedLanguage, event.country());
    }

    static String formatLoginNotification(AuthActivityAlertEvent event) {
        return LoginNotificationLocalizer.format(event, SupportedLanguage.EN).message();
    }

    static String formatLoginNotification(AuthActivityAlertEvent event, SupportedLanguage language) {
        return LoginNotificationLocalizer.format(event, language).message();
    }

    private static List<List<InlineKeyboardButtonDto>> buildActionButtons(
            String deviceSessionId, String confirmLabel, String logoutLabel) {
        if (deviceSessionId == null || deviceSessionId.isBlank()) {
            return null;
        }
        return List.of(List.of(
                new InlineKeyboardButtonDto(confirmLabel, "confirm_login:" + deviceSessionId),
                new InlineKeyboardButtonDto(logoutLabel, "revoke_session:" + deviceSessionId)
        ));
    }
}
