package org.dr.service;

import lombok.extern.slf4j.Slf4j;
import org.dr.config.BotPlatformConfig;
import org.dr.dto.bot.BotAutoReplyRuleDto;
import org.dr.dto.bot.BotIncomingMessageEvent;
import org.dr.dto.bot.BotWebhookUpdatePayload;
import org.dr.model.Bot;
import org.dr.model.enums.ConversationType;
import org.dr.repository.BotRepository;
import org.dr.util.WebhookSecurityValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Asynchronously dispatches incoming user messages addressed to a bot:
 * <ol>
 *   <li>Evaluates built-in {@code autoReplyRules} and sends an immediate automated reply via STOMP.</li>
 *   <li>If {@code webhookUrl} is configured and the bot is active, POSTs the structured JSON update
 *       to the external webhook with {@code X-Bot-Webhook-Secret} and a strict 5-second timeout.</li>
 * </ol>
 */
@Service
@Slf4j
public class BotDispatchService {

    public static final String WEBHOOK_SECRET_HEADER = "X-Bot-Webhook-Secret";

    private final BotRepository botRepository;
    private final MessageService messageService;
    private final RestClient webhookRestClient;
    private final SystemSocBotService systemSocBotService;
    private final WebhookOutboxService webhookOutboxService;

    @Value("${app.bots.allow-insecure-webhooks:false}")
    private boolean allowInsecureWebhooks;

    @Autowired
    public BotDispatchService(
            BotRepository botRepository,
            MessageService messageService,
            @Qualifier(BotPlatformConfig.BOT_WEBHOOK_REST_CLIENT) RestClient webhookRestClient,
            SystemSocBotService systemSocBotService,
            WebhookOutboxService webhookOutboxService) {
        this.botRepository = botRepository;
        this.messageService = messageService;
        this.webhookRestClient = webhookRestClient;
        this.systemSocBotService = systemSocBotService;
        this.webhookOutboxService = webhookOutboxService;
    }

    public BotDispatchService(
            BotRepository botRepository,
            MessageService messageService,
            RestClient webhookRestClient,
            SystemSocBotService systemSocBotService) {
        this(botRepository, messageService, webhookRestClient, systemSocBotService, null);
    }

    public BotDispatchService(
            BotRepository botRepository,
            MessageService messageService,
            RestClient webhookRestClient) {
        this(botRepository, messageService, webhookRestClient, null, null);
    }

    @Async(BotPlatformConfig.BOT_DISPATCH_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onIncomingBotMessage(BotIncomingMessageEvent event) {
        dispatchToBot(event);
    }

    /**
     * Core bot dispatch routine (package/public so unit tests can invoke it synchronously).
     */
    public void dispatchToBot(BotIncomingMessageEvent event) {
        if (event == null || event.botUserId() == null) {
            return;
        }
        if (event.botUserId().equals(event.senderId())) {
            return;
        }

        Optional<Bot> botOpt = botRepository.findByBotUserIdWithUser(event.botUserId());
        if (botOpt.isEmpty()) {
            log.debug("[BotDispatch] No Bot record found for botUserId={}", event.botUserId());
            return;
        }

        Bot bot = botOpt.get();
        if (!bot.isActive()) {
            log.debug("[BotDispatch] Skipping inactive bot {}", bot.getId());
            return;
        }

        boolean isGroup = event.conversationType() == ConversationType.GROUP;
        boolean isSlashCommand = event.text() != null && event.text().trim().startsWith("/");
        boolean hasCallbackData = event.callbackData() != null && !event.callbackData().isBlank();
        boolean isMentioned = isBotMentioned(bot, event);
        if (isGroup && !isSlashCommand && !hasCallbackData && !isMentioned && !bot.isReceiveAllGroupMessages()) {
            return;
        }

        String targetChatId = resolveReplyChatId(event);

        // 0. Built-in native SOC & Admin Operations handler for @system_bot
        if (systemSocBotService != null && systemSocBotService.isSystemSocBot(bot)) {
            boolean handled = systemSocBotService.handleSystemBotMessage(bot, event);
            if (handled) {
                return;
            }
        }

        // 1. Built-in auto-reply rules
        findMatchingRule(bot.getAutoReplyRules(), event.text(), event.callbackData())
                .ifPresent(rule -> {
                    try {
                        messageService.sendBotMessage(
                                bot.getBotUser().getId(),
                                targetChatId,
                                rule.response(),
                                null
                        );
                        log.debug("[BotDispatch] Auto-replied from bot {} to chatId={} (trigger={})",
                                bot.getId(), targetChatId, rule.trigger());
                    } catch (Exception e) {
                        log.warn("[BotDispatch] Failed to send auto-reply for bot {}: {}",
                                bot.getId(), e.getMessage());
                    }
                });

        // 2. External HTTPS webhook delivery
        String webhookUrl = bot.getWebhookUrl();
        if (webhookUrl != null && !webhookUrl.isBlank()) {
            deliverWebhook(bot, event, targetChatId);
        }
    }

    private static BotWebhookUpdatePayload.WebhookReplyToMessage toWebhookReplyToMessage(
            BotIncomingMessageEvent.ReplyToMessageContext ctx) {
        if (ctx == null) {
            return null;
        }
        return BotWebhookUpdatePayload.WebhookReplyToMessage.builder()
                .messageId(ctx.messageId())
                .senderId(ctx.senderId())
                .senderName(ctx.senderName())
                .text(ctx.text())
                .messageType(ctx.messageType())
                .fileUrl(ctx.fileUrl())
                .fileName(ctx.fileName())
                .mimeType(ctx.mimeType())
                .fileSize(ctx.fileSize())
                .build();
    }

    private static boolean isBotMentioned(Bot bot, BotIncomingMessageEvent event) {
        if (Boolean.TRUE.equals(event.isMentioned())) {
            return true;
        }
        if (event.mentionedUserIds() != null && event.botUserId() != null
                && event.mentionedUserIds().contains(event.botUserId())) {
            return true;
        }
        if (bot.getBotUser() != null && bot.getBotUser().getUsername() != null
                && event.text() != null && !event.text().isBlank()) {
            String handle = "@" + bot.getBotUser().getUsername().toLowerCase(Locale.ROOT);
            return event.text().toLowerCase(Locale.ROOT).contains(handle);
        }
        return false;
    }

    private void deliverWebhook(Bot bot, BotIncomingMessageEvent event, String chatId) {
        BotWebhookUpdatePayload payload = BotWebhookUpdatePayload.builder()
                .updateId(event.messageId())
                .message(BotWebhookUpdatePayload.WebhookMessage.builder()
                        .messageId(event.messageId())
                        .chatId(chatId)
                        .conversationId(event.conversationId())
                        .conversationType(event.conversationType() != null ? event.conversationType().name() : null)
                        .sender(BotWebhookUpdatePayload.WebhookSender.builder()
                                .id(event.senderId())
                                .name(event.senderName())
                                .plan(event.senderPlan())
                                .build())
                        .text(event.text())
                        .messageType(event.messageType())
                        .fileUrl(event.fileUrl())
                        .fileName(event.fileName())
                        .mimeType(event.mimeType())
                        .fileSize(event.fileSize())
                        .replyToMessageId(event.replyToMessageId())
                        .replyToSenderId(event.replyToSenderId())
                        .replyToMessage(toWebhookReplyToMessage(event.replyToMessage()))
                        .callbackData(event.callbackData())
                        .mentionedUserIds(event.mentionedUserIds() != null && !event.mentionedUserIds().isEmpty()
                                ? event.mentionedUserIds()
                                : null)
                        .isMentioned(isBotMentioned(bot, event) ? Boolean.TRUE : null)
                        .sentAt(event.sentAt())
                        .build())
                .build();

        if (webhookOutboxService != null) {
            org.dr.model.WebhookOutbox outbox = webhookOutboxService.enqueueWebhook(
                    bot.getId(), bot.getWebhookUrl(), bot.getWebhookSecret(), payload);
            webhookOutboxService.deliverOutboxItem(outbox);
        } else {
            String webhookUrl = bot.getWebhookUrl();
            try {
                WebhookSecurityValidator.validateWebhookUrl(webhookUrl, allowInsecureWebhooks);
            } catch (Exception e) {
                log.warn("[BotDispatch] Webhook delivery skipped for bot {} due to restricted URL ({}) : {}",
                        bot.getId(), webhookUrl, e.getMessage());
                return;
            }

            try {
                RestClient.RequestBodySpec req = webhookRestClient
                        .post()
                        .uri(webhookUrl)
                        .contentType(MediaType.APPLICATION_JSON);

                if (bot.getWebhookSecret() != null && !bot.getWebhookSecret().isBlank()) {
                    req = req.header(WEBHOOK_SECRET_HEADER, bot.getWebhookSecret());
                }

                req.body(payload).retrieve().toBodilessEntity();
                log.debug("[BotDispatch] Delivered webhook update {} to bot {}", event.messageId(), bot.getId());
            } catch (Exception e) {
                log.warn("[BotDispatch] Webhook delivery failed for bot {} ({}): {}",
                        bot.getId(), webhookUrl, e.getMessage());
            }
        }
    }

    static Optional<BotAutoReplyRuleDto> findMatchingRule(
            List<BotAutoReplyRuleDto> rules, String text, String callbackData) {
        if (rules == null || rules.isEmpty()) {
            return Optional.empty();
        }
        String normalizedCallback = callbackData != null ? callbackData.trim().toLowerCase(Locale.ROOT) : null;
        String normalizedText = text != null ? text.trim().toLowerCase(Locale.ROOT) : null;

        for (BotAutoReplyRuleDto rule : rules) {
            if (rule == null || rule.trigger() == null || rule.trigger().isBlank()) {
                continue;
            }
            String trigger = rule.trigger().trim().toLowerCase(Locale.ROOT);
            if (matchesTrigger(trigger, normalizedCallback) || matchesTrigger(trigger, normalizedText)) {
                return Optional.of(rule);
            }
        }
        return Optional.empty();
    }

    private static boolean matchesTrigger(String trigger, String candidate) {
        if (candidate == null || candidate.isEmpty()) {
            return false;
        }
        if (candidate.equals(trigger)) {
            return true;
        }
        // Prefix match for slash commands with arguments (e.g. "/start ref123")
        return trigger.startsWith("/") && candidate.startsWith(trigger + " ");
    }

    private static String resolveReplyChatId(BotIncomingMessageEvent event) {
        if (event.conversationType() == ConversationType.GROUP) {
            return event.conversationId();
        }
        return event.senderId();
    }
}
