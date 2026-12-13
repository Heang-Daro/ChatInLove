package org.dr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.config.BotPlatformConfig;
import org.dr.dto.bot.AuthActivityAlertEvent;
import org.dr.dto.bot.InlineKeyboardButtonDto;
import org.dr.model.Bot;
import org.dr.repository.BotRepository;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Sends official {@code In Love} system notifications to users inside a read-only
 * conversation (e.g., new login alerts), ensuring push notifications are delivered
 * only to the user's OTHER active devices and never to the newly logged-in device (SRP).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SystemNotificationService {

    private final BotRepository botRepository;
    private final MessageService messageService;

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

        String text = formatLoginNotification(event);
        List<List<InlineKeyboardButtonDto>> buttons = buildActionButtons(event.deviceSessionId());

        try {
            messageService.sendBotMessageExcludingDevice(
                    officialBotUserId,
                    event.userId(),
                    text,
                    buttons,
                    event.deviceSessionId()
            );
        } catch (Exception e) {
            log.warn("[SystemNotification] Failed to deliver login notification to user {}: {}",
                    event.userId(), e.getMessage());
        }
    }

    static String formatLoginNotification(AuthActivityAlertEvent event) {
        StringBuilder sb = new StringBuilder();
        sb.append("🔐 New Login to Your In Love Account\n\n");
        sb.append("We noticed a new sign-in to your account:\n");

        String device = formatDevice(event.deviceType(), event.deviceName());
        if (device != null) {
            sb.append("• Device: ").append(device).append("\n");
        }
        if (event.provider() != null && !event.provider().isBlank()) {
            sb.append("• Method: ").append(event.provider().trim()).append("\n");
        }
        if (event.ipAddress() != null && !event.ipAddress().isBlank()) {
            sb.append("• IP: ").append(event.ipAddress().trim()).append("\n");
        }
        String location = formatLocation(event.city(), event.country());
        if (location != null) {
            sb.append("• Location: ").append(location).append("\n");
        }
        Instant ts = event.occurredAt() != null ? event.occurredAt() : Instant.now();
        sb.append("• Time (UTC): ").append(ts).append("\n\n");
        sb.append("If this was you, you can ignore this message. If not, revoke the session and change your password immediately.");
        return sb.toString();
    }

    private static List<List<InlineKeyboardButtonDto>> buildActionButtons(String deviceSessionId) {
        if (deviceSessionId == null || deviceSessionId.isBlank()) {
            return null;
        }
        return List.of(List.of(
                new InlineKeyboardButtonDto("🚫 Not me (Revoke session)", "revoke_session:" + deviceSessionId)
        ));
    }

    private static String formatDevice(String deviceType, String deviceName) {
        boolean hasType = deviceType != null && !deviceType.isBlank();
        boolean hasName = deviceName != null && !deviceName.isBlank();
        if (hasType && hasName) return deviceType.trim() + " (" + deviceName.trim() + ")";
        if (hasName) return deviceName.trim();
        if (hasType) return deviceType.trim();
        return null;
    }

    private static String formatLocation(String city, String country) {
        boolean hasCity = city != null && !city.isBlank();
        boolean hasCountry = country != null && !country.isBlank();
        if (hasCity && hasCountry) return city.trim() + ", " + country.trim();
        if (hasCountry) return country.trim();
        if (hasCity) return city.trim();
        return null;
    }
}
